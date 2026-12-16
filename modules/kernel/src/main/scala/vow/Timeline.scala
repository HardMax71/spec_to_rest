package vow

import vow.Explore.Report
import vow.Flow.State
import vow.InputDomain.Refinement

private[vow] object Timeline:
  final private case class Interval(first: Long, length: BigInt)
  final private case class Span(interval: Interval, offsets: Vector[Int], gaps: Vector[Int])
  final private case class Profile(data: Vector[State], gaps: Vector[Int]) derives CanEqual
  final private case class Sample(key: Profile, fine: Vector[Int], required: BigInt)

  def apply(
      pins: Set[Long],
      held: Int,
      incoming: Int,
      depth: Int,
      budget: Int
  ): Either[Report, Timeline] =
    // Inserting m distinct instants splits a gap into at most m + 1 smaller gaps.
    val refined = (BigInt(incoming) + 1) * (depth + 1L) - 1
    val slots   = (BigInt(held) + 1) * (refined + 1) - 1
    val cuts    = (BigInt(-1) +: pins.toVector.sorted.map(BigInt.apply)) :+ (BigInt(Long.MaxValue) + 1)
    val intervals = cuts.zip(cuts.tail).collect:
      case (a, b) if b > a + 1 => Interval((a + 1).toLong, b - a - 1)
    val count = intervals.map(_.length.min(slots)).sum + pins.size
    Either.cond(
      count <= budget,
      new Timeline(pins, intervals, slots.toInt, depth, refined.toInt),
      Report(
        3,
        "V403 Timestamp refinement exceeds --budget. Narrow the open ports or raise the budget."
      )
    )

  def times(states: Vector[State]): Vector[Long] =
    states.iterator.flatMap(_.valuesIterator).flatMap(_.values.iterator).collect:
      case Scalar.Moment(n) => n
    .toVector.distinct.sorted

final private[vow] class Timeline private (
    pins: Set[Long],
    intervals: Vector[Timeline.Interval],
    slots: Int,
    depth: Int,
    refined: Int
):
  import Timeline.Profile
  import Timeline.Sample
  import Timeline.Span
  import Timeline.times

  private val wide = intervals.filter(_.length > slots)
  val moments: Vector[Scalar] =
    val values = intervals.flatMap: interval =>
      Vector.tabulate(interval.length.min(slots).toInt)(i => interval.first + i)
    (values ++ pins).sorted.map(Scalar.Moment.apply)

  private def layout(states: Vector[State]): Vector[Span] =
    val observed = times(states)
    wide.flatMap: interval =>
      val offsets = observed.collect:
        case time if time >= interval.first && time - interval.first < slots =>
          (time - interval.first).toInt
      Option.when(offsets.nonEmpty):
        val gaps = (-1 +: offsets).zip(offsets :+ slots).map((lo, hi) => hi - lo - 1)
        Span(interval, offsets, gaps)

  private def sample(states: Vector[State]): Sample =
    val spans = layout(states)
    val names = spans.flatMap: span =>
      val start = span.interval.first
      span.offsets.zipWithIndex.map((pos, i) => (start + pos) -> (start + i))
    .toMap
    val data = states.map: state =>
      state.map: (actor, record) =>
        val normalized = record.values.map:
          case Scalar.Moment(n) => Scalar.Moment(names.getOrElse(n, n))
          case scalar           => scalar
        actor -> record.copy(values = normalized)
    val gaps = spans.flatMap(_.gaps)
    val required = spans.map: span =>
      // At least one gap can absorb all spare ticks. Every other refinement is independent.
      val loose   = span.gaps.count(_ >= depth)
      val choices = BigInt(refined - depth)
      (choices + 1).pow(loose) - choices.pow(loose)
    .product
    Sample(Profile(data, gaps.map(_.min(depth))), gaps.map(_.min(refined)), required)

  private def covers(rows: Iterable[Sample]): Boolean =
    rows.groupBy(_.key).valuesIterator.forall: group =>
      group.iterator.map(_.fine).toSet.size == group.head.required

  def coversPairs(pairs: Iterable[(State, State)]): Boolean =
    covers(pairs.map((a, b) => sample(Vector(a, b))))

  def stable(graph: Reachable, shortcut: InputDomain.Shortcut): Either[Report, Refinement[Flow]] =
    val rows = graph.nodes.map(n => sample(n.cases))
    if !covers(rows) then Right(Refinement.Retry(graph.remaining))
    else
      def partition[A](labels: Vector[A]): Vector[Int] =
        val ids = labels.distinct.zipWithIndex.toMap
        labels.map(ids)
      val labels = graph.nodes.map(n => n.cases.head.map((actor, r) => actor -> r.shape))
      val groups = rows.indices.groupBy(i => rows(i).key).values.filter(_.size > 1)
      val cost   = rows.size.toLong + graph.edges.iterator.map(_.size.toLong).sum
      @scala.annotation.tailrec
      def refine(colors: Vector[Int], left: Int): Either[Report, Refinement[Flow]] =
        if groups.isEmpty then Right(Refinement.Complete(graph.flow))
        else if left < cost || groups.exists(group =>
            group.exists(i => colors(i) != colors(group.head))
          )
        then
          val ids    = partition(rows.map(_.key))
          val answer = if left < cost then None else shortcut(graph.copy(remaining = left), ids)
          answer match
            case Some(result) => Left(result)
            case None if left < cost =>
              Left(Report(3, "V403 Timestamp refinement exhausted --budget."))
            case None => Right(Refinement.Retry(left - cost.toInt))
        else
          val next = partition(colors.indices.toVector.map(i =>
            colors(i) -> graph.edges(i).iterator.map(e => colors(e.dest)).toSet
          ))
          val remaining = left - cost.toInt
          if next == colors then Right(Refinement.Complete(graph.flow)) else refine(next, remaining)
      refine(partition(labels), graph.remaining)

  def stretch(state: State): Long => Long =
    val boundaries = layout(Vector(state)).map: span =>
      val interval = span.interval
      val gap      = span.gaps.indexWhere(_ >= refined)
      val before   = span.offsets.lift(gap).getOrElse(slots)
      (interval.first, before, (interval.length - slots).toLong)
    n =>
      boundaries.collectFirst:
        case (start, pos, padding) if n >= start && n - start >= pos && n - start < slots =>
          n + padding
      .getOrElse(n)
