package vow

final private[vow] case class Record(shape: Shape, values: Vector[Int]) derives CanEqual:
  def render(schema: Schema): String =
    val fields = shape.fields.zip(values).map: (f, v) =>
      val text =
        if schema.domains.get(f.kind).contains(Domain.Key) then s"@${f.kind}$v" else v.toString
      s"${f.name}=$text"
    if fields.isEmpty then shape.name else shape.name + fields.mkString("(", ", ", ")")

final private[vow] case class Outcome(
    state: Option[Record],
    requests: List[Record],
    rejection: Option[String]
) derives CanEqual:
  def render(schema: Schema): String =
    val decision = rejection.fold(state.fold("start")(_.render(schema)))("reject " + _)
    requests.foldLeft(decision)((s, r) => s + " emit " + r.render(schema))

final private[vow] class Cell(val route: Route, val values: Vector[Int]):
  def state: Option[Record] =
    route.state.map(s => Record(s, values.take(s.fields.size)))

  def input: Record =
    Record(route.input, values.takeRight(route.input.fields.size))

  def render(schema: Schema): String =
    state.fold("start")(_.render(schema)) + " / " + input.render(schema)

  private def read(a: Atom): Int =
    a match
      case Atom.Number(n) => n
      case Atom.Slot(i)   => values(i)

  private def record(c: Construct): Record =
    Record(c.shape, c.args.map(read))

  def outcome(action: Action): Outcome =
    action match
      case Action.Move(next, effects) => Outcome(Some(record(next)), effects.map(record), None)
      case Action.Reject(code)        => Outcome(state, Nil, Some(code))

  def matches(rule: Rule): Boolean =
    rule.tests.forall(t => t.op.holds(read(t.left), read(t.right)))

  def choose(rule: Rule): Option[Action] =
    if matches(rule) then Some(rule.result) else rule.alternative

  def decide(plan: Plan): Outcome =
    val selected =
      plan.rulesFor(route).iterator.filterNot(_.expectation).flatMap(choose).nextOption()
    outcome(selected.getOrElse(Action.Reject(plan.fallback)))

private[vow] object Examples:
  private def constants(action: Action): List[Int] =
    action match
      case Action.Reject(_) => Nil
      case Action.Move(next, requests) =>
        (next :: requests).flatMap(_.args.collect { case Atom.Number(n) => n })

  def pivots(plan: Plan): List[Int] =
    plan.rules.flatMap { rule =>
      val tests = rule.tests.flatMap(t => List(t.left, t.right)).collect { case Atom.Number(n) =>
        n
      }
      tests ++ constants(rule.result) ++ rule.alternative.toList.flatMap(constants)
    }.distinct.sorted

  // Within an open interval, at most width distinct values can be observed at once.
  private def range(lo: Int, hi: Int, width: Int, pivots: List[Int]): Vector[Int] =
    val cuts      = pivots.filter(n => lo <= n && n <= hi).map(_.toLong)
    val intervals = (lo.toLong - 1 :: cuts).zip(cuts :+ (hi.toLong + 1))
    intervals.flatMap { (left, right) =>
      ((left + 1) until right.min(left + 1 + width)).map(_.toInt)
    }.concat(cuts.map(_.toInt)).sorted.toVector

  final class Space(route: Route, schema: Schema, pivots: List[Int]):
    private val choices = route.fields.groupMapReduce(_.kind)(_ => 1)(_ + _).map: (name, count) =>
      val values = schema.domains(name) match
        case Domain.Key              => Vector.range(0, count)
        case Domain.Range(low, high) => range(low, high, count, pivots)
      name -> values

    private val axes = route.fields.map(f => choices(f.kind))
    val size: BigInt = axes.foldLeft(BigInt(1))((n, a) => n * a.size)

    def cells: Iterator[Cell] =
      axes.foldLeft(Iterator.single(Vector.empty[Int])) { (rows, axis) =>
        rows.flatMap(row => axis.iterator.map(row :+ _))
      }.map(new Cell(route, _))
