package vow

import scala.collection.mutable

object ScalaChecks:
  def emit(checked: Verify.Checked, budget: Int): Either[List[Problem], ScalaTarget.Module] =
    val plan = checked.plan
    val inputs =
      new Examples.Inputs(plan.schema, plan.rules.map(_.route).toSet, Examples.pivots(plan))
    val total = checked.examined + inputs.defaults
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
        s"    expect(${data.state(cell)}, ${data.record("Event", cell.input)}, ${suite.expected(cell.decide(plan))})"
      val helper =
        s"""  private def expect(previous: Option[D.State], input: D.Event, expected: D.Decision): Unit =
           |    val actual = D.decide(previous, input)
           |    if actual != expected then
           |      sys.error(s"$label | $$previous / $$input | expected $$expected | got $$actual")""".stripMargin
      Right(suite.render(suite.decision, s"$total decision", examples, helper))

  final private[vow] class Suite(plan: Plan, label: String):
    val decision       = plan.process + "Decision"
    private val values = mutable.LinkedHashMap.empty[String, String]

    final class Data(schema: Schema, name: String, alias: String):
      private val names = new ScalaTarget.Names(schema, name)

      def scalar(kind: String, value: Int): String =
        val id = s"v_${alias}_${kind}_$value"
        val _ = values.getOrElseUpdate(
          id, {
            val raw = schema.domains(kind) match
              case Domain.Key         => s"\"@$kind$value\""
              case Domain.Range(_, _) => value.toString
            val make    = s"$alias.${names.typeName(kind)}($raw).filter(_ == $raw)"
            val failure = s"$label did not preserve $alias.$kind sample $value"
            s"""  private val $id = $make.getOrElse(sys.error("$failure"))"""
          }
        )
        id

      def record(group: String, data: Record): String =
        val constructor = s"$alias.$group.${ScalaTarget.tag(data.shape)}"
        val arguments = data.shape.fields.zip(data.values).map: (field, value) =>
          s"${ScalaTarget.fieldName(field)} = ${scalar(field.kind, value)}"
        if arguments.isEmpty then constructor else constructor + arguments.mkString("(", ", ", ")")

      def state(cell: Cell): String =
        cell.state.fold("None")(s => s"Some(${record("State", s)})")

    val current = new Data(plan.schema, decision, "D")

    def expected(result: Outcome): String =
      result match
        case Outcome.Reject(reason) => s"""D.Decision.Reject("$reason")"""
        case Outcome.Commit(next, effects) =>
          val requests = effects.map(current.record("Request", _)).mkString("List(", ", ", ")")
          s"D.Decision.Commit(${current.record("State", next)}, $requests)"

    def render(
        module: String,
        count: String,
        examples: Iterator[String],
        helpers: String,
        imports: String = "",
        guard: String = ""
    ): ScalaTarget.Module =
      // Small methods keep larger suites below the JVM bytecode limit per method.
      val batches = examples.grouped(32).zipWithIndex.map: (batch, index) =>
        val body = batch.mkString("\n")
        s"  private def batch$index(): Unit =\n$body"
      .toVector
      val calls = batches.indices.map(i => s"    batch$i()").mkString("\n")
      val name  = module + "Checks"
      val source = s"""package vow.generated.${plan.module.text}
                      |
                      |object $name:
                      |  import _root_.vow.generated.${plan.module.text}.$decision as D$imports
                      |
                      |  def main(args: Array[String]): Unit =
                      |    verify()
                      |    println("OK $label | $count tests passed")
                      |
                      |  def verify(): Unit =
                      |    if D.version != ${plan.version} || D.verification != "CHECKED" then
                      |      sys.error("Expected a checked build of $label")
                      |    if D.sourceHash != "${plan.digest}" then
                      |      sys.error("Decision source changed for $label. Rebuild the module and its tests.")$guard
                      |$calls
                      |
                      |$helpers
                      |
                      |${values.values.mkString("\n")}
                      |
                      |${batches.mkString("\n\n")}
                      |""".stripMargin
      ScalaTarget.Module(name + ".scala", source)
