package vow

import vow.Source.Group

private[vow] object ScalaMigrationChecks:
  def emit(
      mapping: Migration,
      at: Name,
      budget: Int,
      coverage: Examples.Coverage
  ): Either[Problem, ScalaTarget.Module] =
    val inputs = Compare.inputs(mapping.old, mapping.next, Some(mapping)).forTests(coverage, budget)
    val replays =
      inputs.spaces.map(_.size).sum.toLong + inputs.defaults + mapping.previous.replays.examples.map(
        _.decisions.size.toLong
      )
        .sum + JournalChecks.count(mapping.previous)
    val keys      = 2
    val remaining = budget.toLong - replays - keys
    def limit: Problem =
      at.error(
        "V206",
        s"Migration tests exceed $budget inputs.",
        s"Allow $replays decision replays, $keys keys and a test for each distinct record. Raise --budget."
      )
    if remaining < 0 then Left(limit)
    else
      val records = samples(mapping.old, inputs).distinct.take(remaining.toInt + 1).toVector
      if records.size > remaining then Left(limit)
      else
        val total = keys + records.size + replays
        val suite = new Suite(mapping)
        val tests =
          Iterator.range(0, keys).map(suite.key) ++ records.iterator.map(suite.projection) ++
            inputs.testCases.map(suite.replay) ++ mapping.previous.replays.examples.iterator.flatMap(
              suite.named
            )
        Right(suite.render(total, tests))

  private type Sample = (Group, Record)

  private def samples(old: Plan, inputs: Examples.Inputs): Iterator[Sample] =
    val schema = old.schema
    // Exercise every column independently, even on requests that no handler emits.
    def probes(group: Group, shapes: List[Shape]): Iterator[Sample] =
      shapes.iterator.flatMap: shape =>
        val choices = shape.fields.map: field =>
          schema.domains(field.kind) match
            case Domain.Instant => Vector(Scalar.Moment(0L), Scalar.Moment(Long.MaxValue))
            case Domain.Key     => Vector(Scalar.Key(0), Scalar.Key(1))
            case Domain.Range(low, high, _) =>
              Vector(Scalar.Number(low), Scalar.Number(high)).distinct
            case Domain.Series(names, limit, _) =>
              Scalar.Items(Vector.empty) +: names.map(n => Scalar.Items(Vector.fill(limit)(n)))
            case Domain.Choice(members) => members.map(Scalar.Member.apply)
        val base = choices.map(_.head)
        val variants = choices.iterator.zipWithIndex.flatMap: (options, i) =>
          options.iterator.drop(1).map(value => base.updated(i, value))
        (Iterator.single(base) ++ variants).map(row => group -> Record(shape, row))

    val reached = inputs.testCases.flatMap: cell =>
      val result = cell.decide(old) match
        case Outcome.Reject(_) => Iterator.empty
        case Outcome.Commit(state, effects) =>
          Iterator.single(Group.State -> state) ++ effects.iterator.map(Group.Request -> _)
      cell.state.iterator.map(Group.State -> _) ++ Iterator.single(
        Group.Input -> cell.input
      ) ++ result

    probes(Group.State, schema.states) ++ probes(Group.Input, schema.inputs) ++
      probes(Group.Request, schema.requests) ++ reached

  final private class Suite(mapping: Migration):
    private val old     = mapping.old
    private val next    = mapping.next
    private val label   = s"${old.module.text}.${old.process} v${old.version} -> v${next.version}"
    private val suite   = new ScalaChecks.Suite(next, label)
    private val prior   = new suite.Data(old, "Previous", "P")
    private val current = suite.current

    def key(index: Int): String =
      val kind = old.schema.key
      s"""    expect("key", U.key)(${prior.scalar(kind, Scalar.Key(index))}, ${current.scalar(
          kind,
          Scalar.Key(index)
        )})"""

    def projection(sample: Sample): String =
      val (role, data) = sample
      val (group, method, table) = role match
        case Group.State   => ("State", "state", mapping.states)
        case Group.Input   => ("Event", "event", mapping.inputs)
        case Group.Request => ("Request", "request", mapping.requests)
      val before = prior.record(group, data)
      val after  = current.record(group, mapping.translate(data, table))
      s"""    expect("$method", U.$method)($before, $after)"""

    def replay(cell: Cell): String =
      val result = suite.expected(mapping.outcome(cell.decide(old)))
      s"    replay(${prior.state(cell)}, ${prior.record("Event", cell.input)}, $result${suite.pendingArgument(mapping.cell(cell), current)})"

    def named(run: Scenario.Run): Iterator[String] =
      val saved  = new suite.Data(old, "Previous", "P", run.keys)
      val target = new suite.Data(next, suite.decision, "D", run.keys)
      run.decisions.iterator.zipWithIndex.map: (step, index) =>
        val result = suite.expected(mapping.outcome(step.outcome), target)
        val state  = saved.state(step.cell)
        val event  = saved.record("Event", step.cell.input)
        s"""    replay($state, $event, $result${suite.pendingArgument(
            mapping.cell(step.cell),
            target
          )}, " | ${run.label} step ${index + 1}")"""

    def render(total: Long, examples: Iterator[String]): ScalaTarget.Module =
      val name = ScalaMigration.moduleName(mapping)
      val imports = s"""
                       |  import _root_.vow.generated.${old.module.text}.$name as U
                       |  import U.Previous as P""".stripMargin
      val guard = s"""
                     |    if U.fromVersion != ${old.version} || U.toVersion != ${next.version} then
                     |      sys.error("Expected a converter for $label")
                     |    if U.fromHash != "${old.digest}" || U.toHash != D.sourceHash ||
                     |        U.mappingHash != "${mapping.digest}" then
                     |      sys.error("Migration sources changed for $label. Regenerate the converter and tests.")""".stripMargin
      val helpers =
        s"""  private def expect[A, B](kind: String, convert: A => Option[B])(input: A, expected: B): Unit =
           |    val actual = convert(input)
           |    if !actual.contains(expected) then
           |      sys.error(s"$label | $$kind $$input | expected Some($$expected) | got $$actual")
           |
           |  private def replay(previous: Option[P.State], input: P.Event, expected: D.Decision${suite
            .pendingParam}, example: String = ""): Unit =
           |    val saved = previous.map(s => U.state(s).getOrElse(sys.error(s"$label | cannot convert $$s")))
           |${suite.pendingCheck("saved")}
           |    val event = U.event(input).getOrElse(sys.error(s"$label | cannot convert $$input"))
           |    val actual = D.decide(saved, event)
           |    if actual != expected then
           |      sys.error(s"$label$$example | $$previous / $$input | expected $$expected | got $$actual")""".stripMargin
      suite.render(
        name,
        s"$total migration",
        examples,
        helpers,
        mapping.previous,
        Some(mapping),
        imports,
        guard
      )
