package vow

import scala.collection.mutable

object ScalaChecks:
  def emit(checked: Verify.Checked, budget: Int): Either[List[Problem], ScalaTarget.Module] =
    val plan   = checked.plan
    val inputs = Examples.inputs(plan).forTests(checked.solved, budget)
    val total =
      inputs.spaces.map(_.size).sum + inputs.defaults + checked.replays.examples.map(
        _.decisions.size.toLong
      )
        .sum + JournalChecks.count(checked)
    if !checked.proved then Left(checked.unresolved)
    else if total > budget then
      Left(List(plan.module.error(
        "V206",
        s"Test generation needs $total inputs including ${inputs.defaults} default-only routes.",
        s"Set --budget to at least $total or simplify the process."
      )))
    else
      val label = s"${plan.module.text}.${plan.process} v${plan.version}"
      val suite = new Suite(plan, label)
      val examples = inputs.testCases.map: cell =>
        val data = suite.current
        s"    expect(decide, ${data.state(cell)}, ${data.record("Event", cell.input)}, ${suite.expected(cell.decide(plan))}${suite.pendingArgument(cell, data)})"
      val named = checked.replays.examples.iterator.flatMap: run =>
        val data = new suite.Data(plan, suite.decision, "D", run.keys)
        run.decisions.iterator.zipWithIndex.map: (step, index) =>
          val previous = data.state(step.cell)
          val event    = data.record("Event", step.cell.input)
          val result   = suite.expected(step.outcome, data)
          s"""    expect(decide, $previous, $event, $result${suite.pendingArgument(
              step.cell,
              data
            )}, " | ${run.label} step ${index + 1}")"""
      val helper =
        s"""  private def expect(decide: Decide, previous: Option[D.State], input: D.Event, expected: D.Decision${suite
            .pendingParam}, example: String = ""): Unit =${suite.pendingCheck("previous")}
           |    val actual = decide(previous, input)
           |    if actual != expected then
           |      sys.error(s"$label$$example | $$previous / $$input | expected $$expected | got $$actual")""".stripMargin
      Right(suite.render(suite.decision, s"$total decision", examples ++ named, helper, checked))

  final private[vow] class Suite(plan: Plan, label: String):
    val decision         = plan.process + "Decision"
    private val values   = mutable.LinkedHashMap.empty[String, String]
    private val series   = mutable.Map.empty[Vector[String], Int]
    private val keyNames = mutable.LinkedHashMap.empty[String, Int]

    def constants: String =
      values.values.mkString("\n")

    final class Data(
        source: Plan,
        name: String,
        alias: String,
        keys: Vector[String] = Vector.empty,
        sharedNames: Option[ScalaTarget.Names] = None
    ):
      private val names = sharedNames.getOrElse(new ScalaTarget.Names(source, name))

      def scalar(kind: String, value: Scalar): String =
        val t = names.typeName(kind)
        def checked(suffix: String, raw: String): String =
          val id = if sharedNames.isDefined then
            val prefix = if alias == "F" then "sample" else ScalaTarget.memberName(alias)
            s"$prefix${t}_${suffix.stripPrefix("key_")}"
          else s"v_${alias.replace('.', '_')}_${kind.replace('.', '_')}_$suffix"
          val _ = values.getOrElseUpdate(
            id, {
              val make    = s"$alias.$t($raw).filter(_ == $raw)"
              val failure = s"$label did not preserve $alias.$kind sample $suffix"
              if sharedNames.isDefined then
                s"""  private val $id =
                   |    val raw = ${raw.replace("\n", "\n    ")}
                   |    $alias.$t(raw).filter(_ == raw).getOrElse(
                   |      sys.error(s"Expected $alias.$t to preserve sample $$raw")
                   |    )""".stripMargin
              else s"""  private val $id = $make.getOrElse(sys.error("$failure"))"""
            }
          )
          id
        value match
          case Scalar.Moment(ms)     => checked(ms.toString, s"${ms}L")
          case Scalar.Member(member) => s"$alias.$t.$member"
          case Scalar.Invalid(_)     => "sys.error(\"Invalid arithmetic in checked samples\")"
          case Scalar.Items(items) =>
            val raw = names.items(kind, items, alias + ".")
            if sharedNames.isDefined then
              val index = series.getOrElseUpdate(items, series.size + 1)
              checked(s"items$index", raw)
            else s"""$alias.$t($raw).getOrElse(sys.error("Invalid $kind sample"))"""
          case Scalar.Number(n) => checked(n.toString, n.toString)
          case Scalar.Key(index) =>
            val key = keys.lift(index)
            val suffix = key.fold(index.toString)(s =>
              "key_Id" + keyNames.getOrElseUpdate(s, keyNames.size).toString
            )
            val raw = key.fold(source.schema.sampleKey(kind, index))(_.stripPrefix("~"))
            checked(suffix, "\"" + raw + "\"")

      def record(group: String, data: Record): String =
        val constructor = s"$alias.$group.${ScalaTarget.tag(data.shape)}"
        val arguments = data.shape.fields.zip(data.values).map: (field, value) =>
          s"${ScalaTarget.fieldName(field)} = ${scalar(field.kind, value)}"
        if arguments.isEmpty then constructor else constructor + arguments.mkString("(", ", ", ")")

      def post(input: Ledger.Input, policy: JournalPolicy): String =
        def id(index: Int): String =
          scalar(policy.key, Scalar.Key(index))
        def amount(n: Int): String =
          scalar(policy.total.kind, Scalar.Number(n))
        val header = s"${id(input.id)}, ${input.expected}L"
        val action = input.command match
          case JournalRules.Command.Receive(event) =>
            s"event($header, ${record("Event", event)})"
          case JournalRules.Command.Amend(by, total) =>
            s"amend($header, $alias.Authority.$by, ${amount(total)})"
          case JournalRules.Command.Correct(by, target, n) =>
            s"correct($header, $alias.Authority.$by, ${id(target)}, ${amount(n)})"
          case JournalRules.Command.Reverse(by, target) =>
            s"reverse($header, $alias.Authority.$by, ${id(target)})"
        s"$alias.Journal.$action"

      def state(cell: Cell): String =
        cell.state.fold("None")(s => s"Some(${record("State", s)})")

    val current = new Data(plan, decision, "D")

    def pendingArgument(cell: => Cell, data: Data): String =
      if plan.commitments.isEmpty then ""
      else
        val state = cell.state
        val open  = plan.projections.flatMap(d => state.flatMap(d.open))
        open.map(data.record("Commitment", _)).mkString(", List(", ", ", ")")

    def pendingParam: String =
      if plan.commitments.isEmpty then "" else ", pending: List[D.Commitment]"

    def pendingCheck(saved: String): String =
      if plan.commitments.isEmpty then ""
      else
        s"""
           |    val outstanding = $saved.toList.flatMap(D.pending)
           |    if outstanding != pending then
           |      sys.error(s"$label$$example | commitments on $$${saved} | expected $$pending | got $$outstanding")""".stripMargin

    def expected(result: Outcome, data: Data = current): String =
      result match
        case Outcome.Reject(reason) => s"""D.Decision.Reject("$reason")"""
        case Outcome.Commit(next, effects) =>
          val requests = effects.map(data.record("Request", _)).mkString("List(", ", ", ")")
          s"D.Decision.Commit(${data.record("State", next)}, $requests)"

    def render(
        module: String,
        count: String,
        examples: Iterator[String],
        helpers: String,
        original: Verify.Checked,
        migration: Option[Migration] = None,
        imports: String = "",
        guard: String = ""
    ): ScalaTarget.Module =
      val parameter = if migration.isEmpty then "decide: Decide" else ""
      val argument  = if migration.isEmpty then "decide" else ""
      val entry = if migration.isDefined then "  def verify(): Unit ="
      else
        """  type Decide = (Option[D.State], D.Event) => D.Decision
          |
          |  def verify(): Unit =
          |    verifyWith(D.decide)
          |
          |  def verifyWith(decide: Decide): Unit =""".stripMargin
      // Small methods keep larger suites below the JVM bytecode limit per method.
      val batches = examples.grouped(32).zipWithIndex.map: (batch, index) =>
        val body = batch.mkString("\n")
        s"  private def batch$index($parameter): Unit =\n$body"
      .toVector
      val calls   = batches.indices.map(i => s"    batch$i($argument)").mkString("\n")
      val journal = JournalChecks.emit(this, original, plan, migration)
      val name    = module + "Checks"
      val source = s"""package vow.generated.${plan.module.text}
                      |
                      |object $name:
                      |  import _root_.vow.generated.${plan.module.text}.$decision as D$imports
                      |
                      |  def main(args: Array[String]): Unit =
                      |    verify()
                      |    println("OK $label | $count tests passed")
                      |
                      |$entry
                      |    if D.version != ${plan.version} || D.verification != "CHECKED" then
                      |      sys.error("Expected a checked build of $label")
                      |    if D.sourceHash != "${plan.digest}" then
                      |      sys.error("Decision source changed for $label. Rebuild the module and its tests.")$guard
                      |$calls${journal.calls}
                      |
                      |$helpers${journal.methods}
                      |
                      |$constants
                      |
                      |${batches.mkString("\n\n")}
                      |""".stripMargin
      ScalaTarget.Module(name + ".scala", source)
