package vow

import vow.Explore.Report

private[vow] object InputDomain:
  def close(flow: Flow, all: Boolean, budget: Int): Either[Report, Flow] =
    if all && flow.open.nonEmpty then new InputDomain(List(flow)).expand(flow, budget)
    else Right(flow)

final private[vow] class InputDomain(flows: List[Flow]):
  private val actors = flows.flatMap(_.actors.values)
  private val ports =
    flows.flatMap(flow => flow.open.map((id, shape) => flow.actors(id).plan.schema -> shape))
  private val fixed  = flows.flatMap(_.offers).flatMap(_.data.values)
  private val labels = flows.flatMap(_.keys).distinct
  private val pivots =
    (actors.flatMap(a => Examples.pivots(a.plan)) ++ fixed.collect { case Scalar.Number(n) => n })
      .distinct.sorted

  private def counts(schema: Schema, shape: Shape): Map[Domain, Int] =
    shape.fields.groupMapReduce(f => schema.domains(f.kind))(_ => 1)(_ + _)

  private def maximum(rows: List[Map[Domain, Int]]): Map[Domain, Int] =
    rows.flatten.groupMapReduce(_._1)(_._2)(math.max)

  // A delivery can only copy names from the current state and the single external event.
  private val saved = actors.flatMap: a =>
    val schema = a.plan.schema
    maximum(schema.states.map(counts(schema, _)))
  .groupMapReduce(_._1)(_._2)(_ + _)
  private val incoming = maximum(ports.map(counts))
  private val ordered  = actors.flatMap(a => Examples.ordered(a.plan)).toSet.intersect(saved.keySet)
  val exact: Set[Domain] = ordered ++ actors.flatMap: a =>
    Examples.calculated(a.plan).map(a.plan.schema.domains)

  private def fresh(kind: Domain): Int =
    saved.getOrElse(kind, 0) + incoming.getOrElse(kind, 0)

  private val reserved = labels.toSet
  private val names = Iterator.from(0).map(i => s"@Fresh$i").filterNot(reserved)
    .take(fresh(Domain.Key)).toVector

  val moments: Vector[Scalar] =
    val pinned = fixed.collect { case Scalar.Moment(n) => n }.toSet
    val pool   = Iterator.iterate(0L)(_ + 1L).filterNot(pinned).take(fresh(Domain.Instant))
    (pinned ++ pool).toVector.sorted.map(Scalar.Moment.apply)

  def width(domain: Domain): Int =
    if domain == Domain.Key then labels.size + names.size else fresh(domain)

  def expand(flow: Flow, budget: Int): Either[Report, Flow] =
    val inlets = flow.open.toList.sortBy((id, shape) => (id, shape.name))
    val keys   = flow.keys ++ labels.filterNot(flow.keys.toSet) ++ names
    val spaces = inlets.map: (id, shape) =>
      val schema = flow.actors(id).plan.schema
      id -> new Examples.Space(Route(None, shape), schema, pivots, support = Some(this))
    val size = spaces.map(_._2.size).sum
    if ordered(Domain.Instant) && incoming.contains(Domain.Instant) then
      Left(Report(
        3,
        "V403 Ordered timestamps can survive between events. Use closed offers for those inputs."
      ))
    else if size > budget then
      Left(Report(
        3,
        s"V403 Open inputs need $size representative events. Narrow the inputs or raise --budget."
      ))
    else
      val inputs = spaces.flatMap: (id, space) =>
        space.cells.map(cell => Flow.Message(id, cell.input))
      Right(flow.closing(inputs, keys))
