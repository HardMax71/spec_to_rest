package vow

import scala.collection.mutable

private[vow] object ExampleConflict:
  final private case class Claim(at: Name, step: String, answer: Outcome, description: String)

  def apply(schema: Schema, examples: List[Scenario]): Option[Problem] =
    val seen = mutable.Map.empty[(Option[Record], Record), Claim]
    val keys = mutable.Map.empty[String, Int]

    def compare(
        example: Scenario,
        saved: Option[Record],
        step: Scenario.Step,
        index: Int,
        expected: Outcome
    ): Option[Problem] =
      // Sample names are local. Only their equality pattern in this decision is observable.
      val samples = mutable.Map.empty[Int, Int]
      def normalize(record: Record): Record =
        val values = record.values.map:
          case Scalar.Key(i) =>
            val name = example.keys(i)
            val id = if name.startsWith("~") then
              "~" + samples.getOrElseUpdate(i, samples.size).toString
            else name
            Scalar.Key(keys.getOrElseUpdate(id, keys.size))
          case other => other
        record.copy(values = values)
      val observation = saved.map(normalize) -> normalize(step.input)
      val answer = expected match
        case Outcome.Commit(state, work) => Outcome.Commit(normalize(state), work.map(normalize))
        case refusal: Outcome.Reject     => refusal
      val label    = example.name.fold("Trace")(_.text)
      val location = s"$label step $index (line ${step.at.at.line})"
      val current  = Claim(step.at, location, answer, expected.describe(schema, example.keys))
      val first    = seen.getOrElseUpdate(observation, current)
      Option.when(first.answer != current.answer):
        val state = saved.fold("New case")(_.render(schema, example.keys))
        val input = step.input.render(schema, example.keys)
        current.at.error(
          "V214",
          "Two examples require different answers for the same state and event.",
          s"  State  $state\n  Event  $input\n\n  ${first.step}\n    ${first.description}\n  ${current.step}\n    ${current.description}\n\nKeep the distinguishing fact in the state or event, or correct the examples."
        )

    examples.iterator.flatMap: example =>
      val steps = example.steps.iterator.takeWhile(_.expected.nonEmpty)
      val prior = example.steps.iterator.scanLeft(example.initial): (saved, step) =>
        step.expected match
          case Some(Outcome.Commit(next, _)) => Some(next)
          case _                             => saved
      steps.zip(prior).zipWithIndex.flatMap: (pair, i) =>
        val (step, saved) = pair
        step.expected.flatMap(compare(example, saved, step, i + 1, _))
    .nextOption()
