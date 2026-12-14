package vow

final private[vow] case class Record(shape: Shape, values: Vector[Int]) derives CanEqual:
  def render(schema: Schema, keys: Vector[String] = Vector.empty): String =
    val fields = shape.fields.zip(values).map: (f, v) =>
      val text =
        if schema.domains.get(f.kind).contains(Domain.Key) then
          keys.lift(v).getOrElse(s"@${f.kind.replace(".", "")}$v")
        else v.toString
      s"${f.name}=$text"
    if fields.isEmpty then shape.name else shape.name + fields.mkString("(", ", ", ")")

private[vow] object Record:
  def construct(c: Construct, values: Vector[Int]): Record =
    Record(
      c.shape,
      c.args.map {
        case Atom.Number(n) => n
        case Atom.Slot(i)   => values(i)
      }
    )

private[vow] enum Outcome derives CanEqual:
  case Commit(next: Record, requests: List[Record])
  case Reject(reason: String)

  def render(schema: Schema, keys: Vector[String] = Vector.empty): String =
    this match
      case Reject(code) => "reject " + code
      case Commit(next, requests) =>
        requests.foldLeft(next.render(schema, keys))((s, r) =>
          s + " emit " + r.render(schema, keys)
        )

final private[vow] class Cell(val route: Route, val values: Vector[Int]):
  def state: Option[Record] =
    route.state.map(s => Record(s, values.take(s.fields.size)))

  def input: Record =
    Record(route.input, values.takeRight(route.input.fields.size))

  def render(schema: Schema, keys: Vector[String] = Vector.empty): String =
    state.fold("start")(_.render(schema, keys)) + " / " + input.render(schema, keys)

  private def read(a: Atom): Int =
    a match
      case Atom.Number(n) => n
      case Atom.Slot(i)   => values(i)

  private def record(c: Construct): Record =
    Record.construct(c, values)

  def outcome(action: Action): Outcome =
    action match
      case Action.Move(next, effects) => Outcome.Commit(record(next), effects.map(record))
      case Action.Reject(code)        => Outcome.Reject(code)

  def matches(rule: Rule): Boolean =
    rule.tests.forall(t => t.op.holds(read(t.left), read(t.right)))

  def choose(rule: Rule): Option[Action] =
    if matches(rule) then Some(rule.result) else rule.alternative

  private def selection(plan: Plan): Option[(Rule, Action)] =
    plan.rulesFor(route).iterator.filterNot(_.expectation)
      .flatMap(rule => choose(rule).map(rule -> _)).nextOption()

  def decide(plan: Plan): Outcome =
    selection(plan).fold[Outcome](Outcome.Reject(plan.fallback))(pair => outcome(pair._2))

  def reason(plan: Plan): String =
    selection(plan) match
      case None => s"otherwise line ${plan.fallbackAt.line}"
      case Some((rule, _)) =>
        val branch = if route.state.isEmpty then "start" else if matches(rule) then "on" else "else"
        s"$branch line ${rule.at.line}"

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

  final class Inputs(schema: Schema, active: Set[Route], pivots: List[Int]):
    val defaults: Long = (schema.states.size.toLong + 1) * schema.inputs.size - active.size

    def spaces: List[Space] =
      active.toList.sortBy(_.label).map(new Space(_, schema, pivots))

    def testCases: Iterator[Cell] =
      schema.routes.iterator.flatMap: route =>
        val rows = new Space(route, schema, pivots).cells
        if active(route) then rows else rows.take(1)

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
