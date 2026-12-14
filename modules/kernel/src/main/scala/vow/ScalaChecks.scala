package vow

import scala.collection.mutable

object ScalaChecks:
  def emit(checked: Verify.Checked, budget: Int): Either[List[Problem], ScalaTarget.Module] =
    val plan     = checked.plan
    val schema   = plan.schema
    val routes   = (schema.states.size.toLong + 1) * schema.inputs.size
    val defaults = routes - plan.rules.map(_.route).distinct.size
    val total    = checked.examined + defaults
    if !checked.proved then Left(checked.unresolved)
    else if total > budget then
      Left(List(plan.module.error(
        "V206",
        s"Test generation needs $total inputs including $defaults default-only routes.",
        s"Set --budget to at least $total or simplify the process."
      )))
    else Right(new Suite(plan).render(total))

  final private class Suite(plan: Plan):
    private val schema   = plan.schema
    private val decision = plan.process + "Decision"
    private val suite    = decision + "Checks"
    private val label    = s"${plan.module.text}.${plan.process} v${plan.version}"
    private val names    = new ScalaTarget.Names(schema, decision)
    private val values   = mutable.LinkedHashMap.empty[String, String]

    private def scalar(field: Field, value: Int): String =
      val id = s"v_${field.kind}_$value"
      val _ = values.getOrElseUpdate(
        id, {
          val raw = schema.domains(field.kind) match
            case Domain.Key         => s"\"@${field.kind}$value\""
            case Domain.Range(_, _) => value.toString
          val make    = s"D.${names.typeName(field.kind)}($raw).filter(_ == $raw)"
          val failure = s"$label did not preserve ${field.kind} sample $value"
          s"""  private val $id = $make.getOrElse(sys.error("$failure"))"""
        }
      )
      id

    private def record(group: String, data: Record): String =
      val constructor = s"D.$group.${ScalaTarget.tag(data.shape)}"
      val arguments = data.shape.fields.zip(data.values).map: (field, value) =>
        s"${ScalaTarget.fieldName(field)} = ${scalar(field, value)}"
      if arguments.isEmpty then constructor else constructor + arguments.mkString("(", ", ", ")")

    private def expected(result: Outcome): String =
      result match
        case Outcome.Reject(reason) => s"""D.Decision.Reject("$reason")"""
        case Outcome.Commit(next, effects) =>
          val requests = effects.map(record("Request", _)).mkString("List(", ", ", ")")
          s"D.Decision.Commit(${record("State", next)}, $requests)"

    private def example(cell: Cell): String =
      val before  = cell.state.fold("None")(s => s"Some(${record("State", s)})")
      val event   = record("Event", cell.input)
      val outcome = expected(cell.decide(plan))
      s"    expect($before, $event, $outcome)"

    def render(total: Long): ScalaTarget.Module =
      val pivots = Examples.pivots(plan)
      val cases = schema.routes.iterator.flatMap: route =>
        val rows = new Examples.Space(route, schema, pivots).cells
        if plan.rulesFor(route).isEmpty then rows.take(1) else rows

      // Small methods keep larger suites below the JVM bytecode limit per method.
      val batches = cases.grouped(32).zipWithIndex.map: (batch, index) =>
        val body = batch.map(example).mkString("\n")
        s"  private def batch$index(): Unit =\n$body"
      .toVector
      val calls = batches.indices.map(i => s"    batch$i()").mkString("\n")
      val source = s"""package vow.generated.${plan.module.text}
                      |
                      |object $suite:
                      |  import _root_.vow.generated.${plan.module.text}.$decision as D
                      |
                      |  def main(args: Array[String]): Unit =
                      |    verify()
                      |    println("OK $label | $total decision tests passed")
                      |
                      |  def verify(): Unit =
                      |    if D.version != ${plan.version} || D.verification != "CHECKED" then
                      |      sys.error("Expected a checked build of $label")
                      |$calls
                      |
                      |  private def expect(previous: Option[D.State], input: D.Event, expected: D.Decision): Unit =
                      |    val actual = D.decide(previous, input)
                      |    if actual != expected then
                      |      sys.error(s"$label | $$previous / $$input | expected $$expected | got $$actual")
                      |
                      |${values.values.mkString("\n")}
                      |
                      |${batches.mkString("\n\n")}
                      |""".stripMargin
      ScalaTarget.Module(suite + ".scala", source)
