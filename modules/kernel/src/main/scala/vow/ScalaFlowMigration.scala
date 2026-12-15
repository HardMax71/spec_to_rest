package vow

import vow.FlowNames.Variants
import vow.FlowNames.call
import vow.FlowNames.indent
import vow.FlowNames.list
import vow.ScalaTarget.Module
import vow.ScalaTarget.fieldName

final private[vow] class ScalaFlowMigration(
    prior: Flow,
    relation: FlowCompare.Relation,
    from: String,
    to: String,
    budget: Int,
    reconcile: Boolean
):
  private val next   = relation.current
  private val target = next.name.text + "Flow"
  private val name   = target + "Migration"
  private val unique = if relation.complete then
    val groups = relation.rows.groupBy(_.before)
    relation.rows.filter(p => groups(p.before).size == 1)
  else Vector.empty

  def scope: String =
    if relation.complete then
      s"Unique snapshots: ${unique.size} | replay accepted events for ambiguous states."
    else "Replay required | open inputs or more than 256 reachable pairs."

  def files: List[Module] =
    List(Module(name + ".scala", converter), Module(name + "Checks.scala", checks))

  private val beforeNames = new FlowNames(prior)
  private val afterNames  = new FlowNames(next)

  private def adapt(
      source: Variants,
      targetGroup: Variants,
      id: String,
      shape: Shape
  ): String =
    val toNames = afterNames.names(id)
    val read    = "Previous." + source.variant(id, shape)
    val make    = "Current." + targetGroup.variant(id, shape)
    if shape.fields.isEmpty then s"        case $read => Some($make)"
    else
      def action(field: Field): String =
        val value = s"r.${fieldName(field)}"
        val apply = "Current." + toNames.typeName(field.kind)
        prior.actors(id).plan.schema.domains(field.kind) match
          case Domain.Choice(_) => s"Some($apply.fromOrdinal($value.ordinal))"
          case Domain.Series(_, _, _) =>
            val item = "Current." + toNames.itemName(field.kind)
            s"$apply($value.map(x => $item.fromOrdinal(x.ordinal)))"
          case _ => s"$apply($value)"
      val fields = shape.fields.map(field => "next" + field.name.capitalize -> action(field))
      val reads  = fields.map((local, expr) => s"            $local <- $expr")
      val result = call(make, fields.map(_._1))
      s"""        case r: $read =>
         |          for
         |${reads.mkString("\n")}
         |          yield $result""".stripMargin

  private def translate(events: Boolean): String =
    val (method, source, targetGroup) =
      if events then ("event", beforeNames.events, afterNames.events)
      else ("request", beforeNames.requests, afterNames.requests)
    val group = source.group
    val cases = source.ports.map((id, shape) => adapt(source, targetGroup, id, shape))
    val guard = if events then " || !Previous.allows(input)" else ""
    val body = if cases.isEmpty then "None"
    else
      s"if !compatible$guard then None\n    else\n      input match\n" + cases.mkString("\n")
    s"  def $method(input: Previous.$group): Option[Current.$group] =\n    $body"

  private def suite =
    new ScalaChecks.Suite(prior.actors.values.head.plan, name)

  private def snapshots: String =
    if unique.isEmpty then "  def state(saved: Previous.State): Option[Current.State] =\n    None"
    else
      val values  = suite
      val old     = new FlowSamples(values, beforeNames, "Previous", relation.previous.keys)
      val current = new FlowSamples(values, afterNames, "Current", next.keys)
      val parts = unique.grouped(12).zipWithIndex.map: (rows, i) =>
        val entries = rows.map(r => old.state(r.before) + " ->\n" + indent(current.state(r.after)))
        s"  private def part$i: Map[Previous.State, Current.State] =\n" + indent(
          call("Map", entries),
          4
        )
      .toVector
      val table = parts.indices.map(i => s"part$i").mkString(" ++\n    ")
      s"""${values.constants}
         |${parts.mkString("\n")}
         |  private lazy val snapshots = $table
         |
         |  def state(saved: Previous.State): Option[Current.State] =
         |    if compatible then snapshots.get(saved) else None""".stripMargin

  private def converter: String =
    val old = indent(new ScalaFlow(prior, from).definition("Previous"))
    s"""package vow.generated.flows
       |
       |object $name:
       |  import _root_.vow.generated.flows.$target as Current
       |
       |$old
       |
       |  val fromHash: String = "$from"
       |  val toHash: String = "$to"
       |  val requiresReconciliation: Boolean = $reconcile
       |  def compatible: Boolean =
       |    Previous.model == fromHash && Current.model == toHash
       |
       |${translate(true)}
       |
       |${translate(false)}
       |
       |$snapshots
       |
       |  def replay(
       |      saved: Previous.State,
       |      accepted: IterableOnce[Previous.Event]
       |  ): Option[Current.State] =
       |    if !compatible then None
       |    else
       |      val start = Option(Previous.State() -> Current.State())
       |      accepted.iterator.foldLeft(start): (states, input) =>
       |        for
       |          (before, after) <- states
       |          translated <- event(input)
       |          prior <- Previous.decide(before, input, $budget).toOption
       |          next <- Current.decide(after, translated, $budget).toOption
       |          if prior.requests.map(request) == next.requests.map(Some(_))
       |          if Previous.finished(prior.next) == Current.finished(next.next)
       |        yield prior.next -> next.next
       |      .collect { case (prior, next) if prior == saved => next }
       |
       |  def reconcile(active: IterableOnce[Current.State]): Option[Map[String, Int]] =
       |    val empty = Current.State()
       |    val totals = Current.usage(empty, empty).map(r => r.name -> 0).toMap
       |    if !compatible then None
       |    else active.iterator.foldLeft(Option(totals)): (result, s) =>
       |      result.flatMap(Current.Transition(s, Current.usage(empty, s), Nil).reserve)
       |""".stripMargin

  private def checks: String =
    val values  = suite
    val old     = new FlowSamples(values, beforeNames, "Previous", relation.previous.keys)
    val current = new FlowSamples(values, afterNames, "Current", next.keys)
    val rows = relation.rows.take(32).filter(_.history.size <= 64).map: r =>
      val inputs = list(r.history.map(old.event))
      val args =
        List(old.state(r.before), inputs, current.state(r.after), unique.contains(r).toString)
      indent(call("check", args), 4)
    s"""package vow.generated.flows
       |
       |object ${name}Checks:
       |  import _root_.vow.generated.flows.$target as Current
       |  import _root_.vow.generated.flows.$name as U
       |  import U.Previous
       |
       |${values.constants}
       |  private def check(
       |      saved: Previous.State,
       |      events: List[Previous.Event],
       |      expected: Current.State,
       |      direct: Boolean
       |  ): Unit =
       |    val replayed = U.replay(saved, events) == Some(expected)
       |    val converted = U.state(saved) == Option.when(direct)(expected)
       |    if !replayed || !converted || U.reconcile(List(expected)).isEmpty then
       |      sys.error(s"Failed flow migration for $$saved after $$events")
       |
       |  def verify(): Unit =
       |    val from = "$from"
       |    val to = "$to"
       |    if !U.compatible || U.fromHash != from || U.toHash != to then
       |      sys.error("Stale flow converter")
       |${rows.mkString("\n")}
       |
       |  def main(args: Array[String]): Unit =
       |    verify()
       |    println("OK $name | ${rows.size} migration histories")
       |""".stripMargin
