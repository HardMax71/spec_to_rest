package vow

import vow.Explore.Report

private[vow] object InputDomain:
  enum Refinement[+A]:
    case Complete(answer: A)
    case Retry(remaining: Int)

  type Shortcut = (Reachable, Vector[Int]) => Option[Report]

  def sampleKeys(reserved: Set[String], count: Int): Vector[String] =
    Iterator.from(1).map(i => s"sample-$i").filterNot(reserved).take(count).toVector

  def analyze[A >: Report](
      flow: Flow,
      all: Boolean,
      budget: Int
  )(shortcut: Shortcut)(check: Flow => A): A =
    if !all || flow.open.isEmpty then check(flow)
    else
      val domain = new InputDomain(List(flow))
      domain.refine(budget): (clock, remaining) =>
        domain.expand(flow, remaining, clock).flatMap: expanded =>
          clock match
            case None => Right(Refinement.Complete(expanded))
            case Some(grid) =>
              Reachable.build(expanded, 1, remaining).flatMap(grid.stable(_, shortcut))
      .fold(identity, check)

final private[vow] class InputDomain(flows: List[Flow]):
  import InputDomain.Refinement

  private val actors = flows.flatMap(_.actors.values)
  private val ports = flows.flatMap: flow =>
    flow.inlets.map(port => counts(flow.actors(port.actor).plan.schema, port.shape))
  private val fixed  = flows.flatMap(_.offers).flatMap(_.data.values)
  private val labels = flows.flatMap(_.keys).distinct
  private val pivots =
    (actors.flatMap(a => Examples.pivots(a.plan)) ++ fixed.collect { case Scalar.Number(n) => n })
      .distinct.sorted

  private def counts(schema: Schema, shape: Shape): Map[Domain, Int] =
    shape.fields.groupMapReduce(f => schema.domains(f.kind))(_ => 1)(_ + _)

  private def maximum(rows: List[Map[Domain, Int]]): Map[Domain, Int] =
    rows.flatten.groupMapReduce((domain, _) => domain)((_, count) => count)(math.max)

  // A delivery can only copy names from the current state and the single external event.
  private val saved = actors.flatMap: a =>
    val schema = a.plan.schema
    maximum(schema.states.map(counts(schema, _)))
  .groupMapReduce((domain, _) => domain)((_, count) => count)(_ + _)
  private val incoming = maximum(ports)
  private val ordered  = actors.flatMap(a => Examples.ordered(a.plan)).toSet.intersect(saved.keySet)
  val exact: Set[Domain] = ordered ++ actors.flatMap: a =>
    Examples.calculated(a.plan).map(a.plan.schema.domains)

  private def fresh(kind: Domain): Int =
    saved.getOrElse(kind, 0) + incoming.getOrElse(kind, 0)

  private val names = InputDomain.sampleKeys(labels.toSet, fresh(Domain.Key))

  private val pinned = fixed.collect { case Scalar.Moment(n) => n }.toSet
  private val moments: Vector[Scalar] =
    val pool = Iterator.iterate(0L)(_ + 1L).filterNot(pinned).take(fresh(Domain.Instant))
    (pinned ++ pool).toVector.sorted.map(Scalar.Moment.apply)

  def refine[A](budget: Int)(
      attempt: (Option[Timeline], Int) => Either[Report, Refinement[A]]
  ): Either[Report, A] =
    val timed = ordered(Domain.Instant) && incoming.contains(Domain.Instant)
    @scala.annotation.tailrec
    def loop(depth: Int, limit: Int): Either[Report, A] =
      val grid = if !timed then Right(None)
      else
        Timeline(pinned, saved(Domain.Instant), incoming(Domain.Instant), depth, limit).map(Some(_))
      grid.flatMap(attempt(_, limit)) match
        case Left(problem)                      => Left(problem)
        case Right(Refinement.Complete(answer)) => Right(answer)
        case Right(Refinement.Retry(remaining)) => loop((depth * 2).max(1), remaining)
    loop(0, budget)

  def width(domain: Domain): Int =
    if domain == Domain.Key then labels.size + names.size else fresh(domain)

  def expand(flow: Flow, budget: Int, clock: Option[Timeline]): Either[Report, Flow] =
    val keys    = flow.keys ++ labels.filterNot(flow.keys.toSet) ++ names
    val support = Examples.Support(width, exact, clock.fold(moments)(_.moments))
    val spaces = flow.inlets.map: port =>
      val id     = port.actor
      val shape  = port.shape
      val schema = flow.actors(id).plan.schema
      id -> new Examples.Space(Route(None, shape), schema, pivots, support = Some(support))
    val size = spaces.iterator.map((_, space) => space.size).sum
    if size > budget then
      Left(Report(
        3,
        s"V403 Open inputs need $size representative events. Narrow the inputs or raise --budget."
      ))
    else
      val inputs = spaces.flatMap: (id, space) =>
        space.cells.map(cell => Flow.Message(id, cell.input))
      Right(flow.closing(inputs, keys, clock))
