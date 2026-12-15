package vow

import cats.data.Validated
import cats.syntax.all.*
import vow.JournalRules.Command
import vow.JournalRules.Post
import vow.Resolve.Checked

private[vow] object Ledger:
  type Input = Post[Record, Int, Int, String]
  def translatePost(input: Input, mapping: Migration): Input =
    input.command match
      case Command.Receive(event) =>
        input.copy(command = Command.Receive(mapping.translate(event, mapping.inputs)))
      case _ => input

  final case class Step(at: Name, input: Input, expected: Option[Outcome])
  final case class Reading(input: Input, outcome: Outcome, revision: Long, saved: Option[Record])
  final case class Run(label: String, keys: Vector[String], readings: List[Reading]):
    def render(plan: Plan): String =
      val lines = readings.zipWithIndex.map: (step, index) =>
        val input = step.input
        val command = input.command match
          case Command.Receive(event)         => event.render(plan.schema, keys)
          case Command.Amend(by, n)           => s"amend by $by to $n"
          case Command.Correct(by, target, n) => s"correct ${keys(target)} by $by to $n"
          case Command.Reverse(by, target)    => s"reverse ${keys(target)} by $by"
        val answer = step.outcome.render(plan.schema, keys)
        val duties =
          plan.projections.flatMap(d => step.saved.flatMap(d.open)).map(_.render(plan.schema, keys))
        val pending = if duties.isEmpty then "none" else duties.mkString(", ")
        s"  ${index + 1}. ${keys(input.id)} at ${input.expected} $command -> $answer | revision ${step.revision} | pending $pending"
      (label :: lines).mkString("\n")

  final case class History(label: String, keys: Vector[String], steps: List[Step]):
    def translate(mapping: Migration): History =
      val converted = steps.map: step =>
        step.copy(
          input = translatePost(step.input, mapping),
          expected = step.expected.map(mapping.outcome)
        )
      copy(steps = converted)

    def replay(plan: Plan): Either[Problem, Run] =
      plan.journal.toRight(plan.module.error("V132", "This process has no journal.")).flatMap:
        policy =>
          val rules = policy.rules(plan)
          @scala.annotation.tailrec
          def loop(book: rules.Book, rest: List[Step], index: Int, seen: List[Reading])
              : Either[Problem, Run] =
            rest match
              case Nil => Right(Run(label, keys, seen.reverse))
              case step :: tail =>
                val result = book.append(step.input)
                val next   = result.getOrElse(book)
                val actual = result.fold(
                  Outcome.Reject.apply,
                  updated =>
                    Outcome.Commit(updated.entries.last.state, updated.entries.last.requests)
                )
                step.expected match
                  case Some(expected) if expected != actual =>
                    Left(step.at.error(
                      "V208",
                      s"$label step $index failed at revision ${book.revision}.",
                      s"Expected ${expected.render(plan.schema, keys)}. Got ${actual.render(plan.schema, keys)}."
                    ))
                  case _ =>
                    val reading = Reading(step.input, actual, next.revision, next.state)
                    loop(next, tail, index + 1, reading :: seen)
          loop(rules.empty, steps, 1, Nil)

  def resolve(
      schema: Schema,
      policy: Option[JournalPolicy],
      name: Option[Name],
      entries: List[Source.Post]
  ): Checked[History] =
    val reader = new Scenario.Reader(schema)
    val journal = policy.toValidNec(entries.head.id.error(
      "V132",
      "Declare a journal before posting a history."
    ))
    journal.andThen: rules =>
      def actor(by: Name): Checked[String] =
        Option.when(rules.ports.contains(by.text))(by.text)
          .toValidNec(by.error("V132", s"Unknown journal source '${by.text}'."))
      def amount(value: Name): Checked[Int] =
        reader.resolver.literal(value, rules.total.kind)
      val checked = entries.traverse: entry =>
        val id = reader.key(entry.id.text)
        val version = entry.revision.text.toLongOption.toValidNec(
          entry.revision.error(
            "V133",
            "The expected revision must fit a nonnegative 64-bit integer."
          )
        )
        val command: Checked[Command[Record, Int, Int, String]] = entry.command match
          case Source.Command.Receive(event) =>
            reader.record(event, schema.inputs, "source event").map(Command.Receive.apply)
          case Source.Command.Amend(by, n) =>
            (actor(by), amount(n)).mapN(Command.Amend.apply)
          case Source.Command.Correct(by, target, n) =>
            (actor(by), amount(n)).mapN((who, count) =>
              Command.Correct(who, reader.key(target.text), count)
            )
          case Source.Command.Reverse(by, target) =>
            actor(by).map(who => Command.Reverse(who, reader.key(target.text)))
        val required = Validated.condNec(
          name.isEmpty || entry.expected.nonEmpty,
          (),
          entry.id.error("V115", "A named history needs an expected answer for every post.")
        )
        (version, command, entry.expected.traverse(reader.result), required).mapN:
          (revision, action, answer, _) => Step(entry.id, Post(id, revision, action), answer)
      checked.map(steps => History(name.fold("History")(_.text), reader.labels, steps))
