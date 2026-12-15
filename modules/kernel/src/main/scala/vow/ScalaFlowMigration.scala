package vow

import vow.Flow.Message
import vow.Flow.State
import vow.ScalaTarget.Module
import vow.ScalaTarget.Names
import vow.ScalaTarget.fieldName
import vow.ScalaTarget.tag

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

  private def adapt(id: String, shape: Shape, group: String, wrapper: String): String =
    val owner   = "P_" + id
    val origin  = prior.actors(id).plan
    val toNames = new Names(next.actors(id).plan, owner)
    val source  = s"Previous.$owner.$group.${tag(shape)}"
    val read    = if shape.fields.isEmpty then source else s"r: $source"
    val make    = s"Current.$owner.$group.${tag(shape)}"
    def action(field: Field): String =
      val value  = s"r.${fieldName(field)}"
      val prefix = s"Current.$owner."
      val apply  = prefix + toNames.typeName(field.kind)
      origin.schema.domains(field.kind) match
        case Domain.Choice(_) => s"Some($apply.fromOrdinal($value.ordinal))"
        case Domain.Series(_, _, _) =>
          s"$apply($value.map(x => $prefix${toNames.itemName(field.kind)}.fromOrdinal(x.ordinal)))"
        case _ => s"$apply($value)"
    val call = if shape.fields.isEmpty then s"Some(Current.$group.$wrapper($make))"
    else
      val fields     = shape.fields.zipWithIndex
      val readFields = fields.map((f, i) => s"v$i <- ${action(f)}").mkString("; ")
      val args       = fields.map((_, i) => s"v$i").mkString(", ")
      s"for { $readFields } yield Current.$group.$wrapper($make($args))"
    s"        case Previous.$group.$wrapper($read) => $call"

  private def translate(events: Boolean): String =
    val (method, group, prefix) =
      if events then ("event", "Event", "To_") else ("request", "Request", "From_")
    val all = prior.actors.toList.sortBy(_._1).flatMap: (id, actor) =>
      val schema = actor.plan.schema
      val records = if events then schema.inputs
      else if schema.requests.exists(r => !prior.links.contains(id -> r)) then schema.requests
      else Nil
      records.map(id -> _)
    val public = all.filter: (id, shape) =>
      if events then
        prior.open(id -> shape) || prior.offers.exists(m => m.actor == id && m.data.shape == shape)
      else !prior.links.contains(id -> shape)
    val cases    = public.map((id, shape) => adapt(id, shape, group, prefix + id))
    val fallback = Option.when(cases.size != all.size)("        case _ => None")
    val guard    = if events then " || !Previous.allows(input)" else ""
    val body = if all.isEmpty then "None"
    else
      (s"if !compatible$guard then None\n    else\n      input match" :: (cases ++ fallback))
        .mkString("\n")
    s"  def $method(input: Previous.$group): Option[Current.$group] =\n    $body"

  private def suite =
    new ScalaChecks.Suite(prior.actors.values.head.plan, name)

  final private class Data(values: ScalaChecks.Suite, alias: String, flow: Flow):
    private def record(actor: String, group: String, data: Record): String =
      val owner = "P_" + actor
      new values.Data(flow.actors(actor).plan, owner, alias + "." + owner, flow.keys).record(
        group,
        data
      )

    def state(saved: State): String =
      val fields = saved.toList.sortBy(_._1).map: (id, r) =>
        s"s_$id = Some(${record(id, "State", r)})"
      fields.mkString(alias + ".State(", ", ", ")")

    def event(message: Message): String =
      val id = message.actor
      s"$alias.Event.To_$id(${record(id, "Event", message.data)})"

  private def snapshots: String =
    if unique.isEmpty then "  def state(saved: Previous.State): Option[Current.State] =\n    None"
    else
      val values  = suite
      val old     = new Data(values, "Previous", relation.previous)
      val current = new Data(values, "Current", next)
      val parts = unique.grouped(12).zipWithIndex.map: (rows, i) =>
        val entries = rows.map(r => old.state(r.before) + " -> " + current.state(r.after))
        s"  private def part$i: Map[Previous.State, Current.State] =\n    Map(" + entries.mkString(
          ",\n      "
        ) + ")"
      .toVector
      val table = parts.indices.map(i => s"part$i").mkString(" ++ ")
      s"""${values.constants}
         |${parts.mkString("\n")}
         |  private lazy val snapshots = $table
         |
         |  def state(saved: Previous.State): Option[Current.State] =
         |    if compatible then snapshots.get(saved) else None""".stripMargin

  private def converter: String =
    val old = new ScalaFlow(prior, from).definition("Previous").linesIterator.map(line =>
      if line.isEmpty then "" else "  " + line
    ).mkString("\n")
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
       |  def replay(saved: Previous.State, accepted: IterableOnce[Previous.Event]): Option[Current.State] =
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
    val old     = new Data(values, "Previous", relation.previous)
    val current = new Data(values, "Current", next)
    val rows = relation.rows.take(32).filter(_.history.size <= 64).map: r =>
      val inputs = r.history.map(old.event).mkString("List(", ", ", ")")
      s"    check(${old.state(r.before)}, $inputs, ${current.state(r.after)}, ${unique.contains(r)})"
    s"""package vow.generated.flows
       |
       |object ${name}Checks:
       |  import _root_.vow.generated.flows.$target as Current
       |  import _root_.vow.generated.flows.$name as U
       |  import U.Previous
       |
       |${values.constants}
       |  private def check(saved: Previous.State, events: List[Previous.Event], expected: Current.State, direct: Boolean): Unit =
       |    if U.replay(saved, events) != Some(expected) || U.state(saved) != Option.when(direct)(expected) ||
       |        U.reconcile(List(expected)).isEmpty then
       |      sys.error(s"Failed flow migration for $$saved after $$events")
       |
       |  def verify(): Unit =
       |    if !U.compatible || U.fromHash != "$from" || U.toHash != "$to" then sys.error("Stale flow converter")
       |${rows.mkString("\n")}
       |
       |  def main(args: Array[String]): Unit =
       |    verify()
       |    println("OK $name | ${rows.size} migration histories")
       |""".stripMargin
