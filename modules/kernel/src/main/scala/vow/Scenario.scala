package vow

import cats.data.Validated
import cats.syntax.all.*
import vow.Resolve.Checked
import vow.Resolve.orDiagnostics

import scala.collection.mutable

final private[vow] case class Scenario(
    name: Option[Name],
    initial: Option[Record],
    steps: List[Scenario.Step],
    keys: Vector[String]
):
  def identities: Vector[Option[String]] =
    keys.map(key => Option.unless(key.startsWith("~"))(key))

  def replay(plan: Plan): Either[Problem, Scenario.Run] =
    val label  = name.fold("Trace")(_.text)
    val schema = plan.schema
    @scala.annotation.tailrec
    def advance(
        rest: List[Scenario.Step],
        saved: Option[Record],
        index: Int,
        seen: List[Scenario.Decision]
    ): Either[Problem, Scenario.Run] =
      rest match
        case Nil => Right(Scenario.Run(label, keys, seen.reverse))
        case step :: tail =>
          val cell   = Cell(saved, step.input)
          val actual = cell.decide(plan)
          step.expected match
            case Some(expected) if actual != expected =>
              Left(step.at.error(
                "V208",
                s"$label failed at step $index.",
                s"${cell.describe(schema, keys)}\n\n  Expected  ${expected.describe(schema, keys)}\n  Actual    ${actual.describe(schema, keys)}\n\nCheck ${cell.reason(plan)}."
              ))
            case _ =>
              val next = actual match
                case Outcome.Commit(state, _) => Some(state)
                case Outcome.Reject(_)        => saved
              advance(tail, next, index + 1, Scenario.Decision(cell, actual) :: seen)
    advance(steps, initial, 1, Nil)

object Scenario:
  final private[vow] case class Step(at: Name, input: Record, expected: Option[Outcome])
  final private[vow] case class Decision(cell: Cell, outcome: Outcome)
  final private[vow] case class Run(label: String, keys: Vector[String], decisions: List[Decision]):
    def render(plan: Plan, explain: Boolean): String =
      val lines = decisions.zipWithIndex.map: (step, index) =>
        val input  = step.cell.render(plan.schema, keys)
        val result = step.outcome.render(plan.schema, keys)
        val duties = if plan.commitments.isEmpty then ""
        else
          val saved = step.outcome match
            case Outcome.Commit(state, _) => Some(state)
            case Outcome.Reject(_)        => step.cell.state
          val open =
            plan.projections.flatMap(d => saved.flatMap(d.open)).map(_.render(plan.schema, keys))
          " | pending " + (if open.isEmpty then "none" else open.mkString(", "))
        val detail = if explain then step.cell.explain(plan) else ""
        val shown = if input.length + result.length <= 70 then s"$input -> $result"
        else
          input.replace(" / ", "\n     on ") + "\n     -> " + result.replace(
            " emit ",
            "\n     emit "
          )
        s"  ${index + 1}. $shown\n     ${step.cell.reason(plan)}$duties$detail"
      (label :: lines).mkString("\n")

  final private[vow] class Reader(
      schema: Schema,
      keys: mutable.LinkedHashMap[String, Int] = mutable.LinkedHashMap.empty[String, Int],
      samples: Map[String, Name] = Map.empty
  ):
    val resolver = new Resolve.Resolver(schema)

    def key(id: String): Int =
      keys.getOrElseUpdate(id.stripPrefix("\"").stripSuffix("\""), keys.size)

    def labels: Vector[String] =
      keys.keysIterator.toVector

    def value(arg: Name, field: Field): Checked[Scalar] =
      val kind = field.kind
      if samples.contains(arg.text) then
        val literal = samples(arg.text)
        if literal.text.endsWith("ms") && literal.text.headOption.exists(_.isDigit) then
          value(literal, field)
        else if schema.aliases.getOrElse(kind, kind) == literal.text && schema.domains(
            kind
          ) == Domain.Key
        then
          Scalar.Key(key("~" + arg.text)).validNec
        else
          arg.error(
            "V152",
            s"Expected $kind for '${field.name}', but ${arg.text} is ${literal.text}."
          ).invalidNec
      else if (arg.text.startsWith("@") || arg.text.startsWith("\"")) && schema.domains(
          kind
        ) == Domain.Key
      then
        if samples.valuesIterator.exists(_.text == schema.aliases.getOrElse(kind, kind)) then
          arg.error("V153", s"Use either exact keys or named samples for $kind.").invalidNec
        else Scalar.Key(key(arg.text)).validNec
      else if samples.nonEmpty && arg.text.headOption.exists(_.isLower) then
        arg.error("V151", s"Unknown sample '${arg.text}'. Declare it with given.").invalidNec
      else if arg.text.headOption.exists(_.isDigit) && arg.text.endsWith("ms") then
        if schema.domains(kind) != Domain.Instant then
          arg.error("V129", s"A timestamp cannot provide a $kind value.").invalidNec
        else
          arg.text.stripSuffix("ms").toLongOption.map(Scalar.Moment.apply)
            .toValidNec(arg.error(
              "V129",
              "Expected milliseconds between 0 and 9223372036854775807."
            ))
      else if arg.text.startsWith("[") then resolver.items(arg, kind).map(Scalar.Items.apply)
      else if arg.text.headOption.exists(_.isDigit) then
        resolver.literal(arg, kind).map(Scalar.Number.apply)
      else if arg.text.headOption.exists(_.isUpper) then
        resolver.member(arg, kind).map(Scalar.Member.apply)
      else
        val example = schema.domains(kind) match
          case Domain.Instant              => "1700000000000ms"
          case Domain.Key                  => "\"file-12\""
          case Domain.Range(low, _, scale) => Numbers.render(low, scale)
          case Domain.Series(_, _, _)      => "[]"
          case Domain.Choice(members)      => members.head
        arg.error(
          "V114",
          s"Expected a concrete $kind value for '${field.name}'.",
          s"Use a named assignment such as '${field.name} = $example'."
        ).invalidNec

    def record(pattern: Source.Value, options: List[Shape], group: String): Checked[Record] =
      val literals = pattern.entries.traverse:
        case Source.Binding(field, Source.Expression.Value(name)) =>
          Some(Source.Binding(field, name))
        case _ => None
      literals match
        case None =>
          pattern.name.error("V114", "Use concrete values in traces and offers.").invalidNec
        case Some(entries) =>
          val concrete = Source.Pattern(pattern.name, entries)
          resolver.matchFields(concrete, options, group).andThen: matched =>
            matched.arguments.zip(matched.shape.fields).traverse(value).map(Record(
              matched.shape,
              _
            ))

    def result(action: Source.Action): Checked[Outcome] =
      action match
        case Source.Action.Reject(reason) => Outcome.Reject(reason.text).validNec
        case Source.Action.Move(state, requests) =>
          (
            record(state, schema.states, "state"),
            requests.traverse(record(_, schema.requests, "sink request"))
          )
            .mapN(Outcome.Commit.apply)

  private[vow] def resolve(
      schema: Schema,
      name: Option[Name],
      trace: Source.Trace
  ): Checked[Scenario] =
    val declarations = trace.fixtures
    val names        = Resolve.unique(declarations.map(_.name))
    val types = declarations.traverse_ : f =>
      val t = f.value.text
      val known =
        schema.domains.exists((k, v) => v == Domain.Key && schema.aliases.getOrElse(k, k) == t)
      val time = t.endsWith("ms") && t.stripSuffix("ms").toLongOption.nonEmpty
      Validated.condNec(
        known || time,
        (),
        f.value.error("V150", "Use a declared key type or a valid timestamp.")
      )
    val reader  = new Reader(schema, samples = declarations.map(f => f.name.text -> f.value).toMap)
    val initial = trace.initial.traverse(reader.record(_, schema.states, "state"))
    val steps = trace.entries.traverse: entry =>
      val input = reader.record(entry.input, schema.inputs, "source event")
      val required = Validated.condNec(
        name.isEmpty || entry.expected.isDefined,
        (),
        entry.input.name.error(
          "V115",
          "An example must give an answer for every event.",
          "Add '-> State(...)' with any requests, or '-> reject Reason'."
        )
      )
      (input, entry.expected.traverse(reader.result)).mapN: (event, expected) =>
        Step(entry.input.name, event, expected)
      .productL(required)
    val scenario = (initial, steps).mapN: (start, entries) =>
      Scenario(name, start, entries, reader.labels)
    scenario <* names <* types

  final private[vow] case class Replays(examples: List[Run], journals: List[Ledger.Run])

  private[vow] def verify(
      plan: Plan,
      cases: List[Scenario],
      histories: List[Ledger.History],
      budget: Int
  ): Either[List[Problem], Replays] =
    val count = cases.foldLeft(0L)(_ + _.steps.size) + histories.foldLeft(0L)(_ + _.steps.size)
    if count > budget then
      val at = cases.headOption.flatMap(_.steps.headOption).map(_.at)
        .orElse(histories.headOption.flatMap(_.steps.headOption).map(_.at)).getOrElse(plan.module)
      Left(List(at.error(
        "V207",
        s"Examples need $count steps.",
        s"Set --budget to at least $count."
      )))
    else
      (
        cases.traverse(_.replay(plan).toValidatedNec),
        histories.traverse(_.replay(plan).toValidatedNec)
      )
        .mapN(Replays.apply).orDiagnostics.leftMap: failures =>
          ExampleConflict(plan.schema, cases).toList ++ failures

  def run(
      checked: Verify.Checked,
      trace: Option[Source.Trace],
      budget: Int,
      explain: Boolean = false
  ): Either[List[Problem], String] =
    val plan = checked.plan
    val runs = trace match
      case None if checked.replays.examples.isEmpty && checked.replays.journals.isEmpty =>
        Left(List(plan.module.error(
          "V209",
          "This process has no named examples.",
          "Add an 'expect Name { ... }' example after the process or pass a trace file."
        )))
      case None => Right(checked.replays)
      case Some(input) if input.posts.nonEmpty =>
        Ledger.resolve(plan.schema, plan.journal, None, input.posts).orDiagnostics
          .flatMap(history => verify(plan, Nil, List(history), budget))
      case Some(input) =>
        resolve(plan.schema, None, input).orDiagnostics
          .flatMap(example => verify(plan, List(example), Nil, budget))
    if !checked.proved then Left(checked.unresolved)
    else
      runs.map: completed =>
        val header =
          s"SIMULATED | ${plan.module.text}.${plan.process} v${plan.version} | no requests sent"
        (header :: (completed.examples.map(_.render(plan, explain)) ++ completed.journals.map(
          _.render(plan)
        )))
          .mkString("\n")
