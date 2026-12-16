package vow

final private[vow] case class Record(shape: Shape, values: Vector[Scalar]) derives CanEqual:
  def render(schema: Schema, keys: Vector[String] = Vector.empty): String =
    val fields = shape.fields.zip(values).map: (f, v) =>
      val text = v match
        case Scalar.Key(index) =>
          keys.lift(index) match
            case None                                      => s"sample${f.kind}${index + 1}"
            case Some(name) if name.startsWith("~")        => name.drop(1)
            case Some(raw) if raw.matches("@[A-Za-z0-9]+") => raw
            case Some(raw)                                 => s"\"$raw\""
        case Scalar.Moment(ms)      => s"${ms}ms"
        case Scalar.Number(value)   => Numbers.show(schema.domains(f.kind), value)
        case Scalar.Items(items)    => items.mkString("[", ",", "]")
        case Scalar.Invalid(reason) => reason
        case Scalar.Member(name)    => name
      if text == f.name then f.name else s"${f.name}=$text"
    if fields.isEmpty then shape.name else shape.name + fields.mkString("(", ", ", ")")

private[vow] object Record:
  def construct(c: Construct, values: Vector[Scalar]): Record =
    Record(c.shape, c.args.map(_.read(values)))

private[vow] enum Outcome derives CanEqual:
  case Commit(next: Record, requests: List[Record])
  case Reject(reason: String)

  def describe(schema: Schema, keys: Vector[String] = Vector.empty): String =
    this match
      case Reject(reason) => s"Reject with $reason"
      case Commit(next, requests) =>
        val effects = requests.map(_.render(schema, keys))
        val action  = if effects.isEmpty then "" else effects.mkString(" and request ", ", ", "")
        s"Move to ${next.render(schema, keys)}$action"

  def render(schema: Schema, keys: Vector[String] = Vector.empty): String =
    this match
      case Reject(code) => "reject " + code
      case Commit(next, requests) =>
        requests.foldLeft(next.render(schema, keys))((s, r) =>
          s + " emit " + r.render(schema, keys)
        )

private[vow] object Cell:
  final case class Selection(rule: Rule, action: Action)

  def apply(previous: Option[Record], input: Record): Cell =
    val route  = Route(previous.map(_.shape), input.shape)
    val values = previous.fold(input.values)(saved => saved.values ++ input.values)
    new Cell(route, values)

final private[vow] class Cell(val route: Route, val values: Vector[Scalar]):
  def state: Option[Record] =
    route.state.map(s => Record(s, values.take(s.fields.size)))

  def input: Record =
    Record(route.input, values.takeRight(route.input.fields.size))

  def render(schema: Schema, keys: Vector[String] = Vector.empty): String =
    state.fold("start")(_.render(schema, keys)) + " / " + input.render(schema, keys)

  def describe(schema: Schema, keys: Vector[String] = Vector.empty): String =
    val from = state.fold("New case")(_.render(schema, keys))
    s"  State     $from\n  Event     ${input.render(schema, keys)}"

  private def record(c: Construct): Record =
    Record.construct(c, values)

  def outcome(action: Action): Outcome =
    action match
      case Action.Move(next, effects) => Outcome.Commit(record(next), effects.map(record))
      case Action.Reject(code)        => Outcome.Reject(code)

  def matches(rule: Rule): Boolean =
    DecisionCompiler.applies(rule, values)

  def choose(rule: Rule): Option[Action] =
    DecisionCompiler.answer(rule, values)

  def selection(plan: Plan): Option[Cell.Selection] =
    DecisionCompiler.choose(this, plan)

  def decide(plan: Plan): Outcome =
    selection(plan).fold[Outcome](Outcome.Reject(plan.fallback))(chosen => outcome(chosen.action))

  def explain(plan: Plan): String =
    val rules = plan.rulesFor(route).filterNot(_.expectation)
    if rules.isEmpty then "\n     No handler for this state and event."
    else
      def label(atom: Atom): String =
        atom match
          case Atom.Call(policy, slots) =>
            policy.name + slots.map(i => label(Atom.Slot(i))).mkString("(", ", ", ")")
          case Atom.Slot(index)      => route.reference(index)
          case Atom.Member(_, value) => value
          case Atom.Items(_, data)   => data.mkString("[", ",", "]")
          case Atom.Number(n)        => n.toString
          case _                     => "expression"
      val grouped = rules.exists(_.owner.nonEmpty)
      val shown   = if grouped then rules.filter(matches) else rules
      shown.map: rule =>
        def displayTest(t: Test): String =
          val kind = List(t.left, t.right).collectFirst { case Atom.Slot(i) =>
            plan.schema.domains(route.fields(i).kind)
          }
          def display(a: Atom): String =
            a match
              case Atom.Number(n) => kind.fold(n.toString)(Numbers.show(_, n))
              case _              => label(a)
          val check = s"${display(t.left)} ${t.op.symbol} ${display(t.right)}"
          if grouped && t.matches(values) then check
          else if t.matches(values) then "yes  " + check else "no   " + check
        val guards =
          rule.tests.map(displayTest) ++ rule.unless.filterNot(_.matches(values)).map(displayTest)
        val matched = if matches(rule) then "matched"
        else if rule.alternative.nonEmpty then "else" else "skipped"
        val detail =
          if guards.isEmpty then "unconditional" else guards.mkString("\n       ", "\n       ", "")
        if grouped then if guards.isEmpty then "" else detail
        else s"\n     line ${rule.at.line} | $matched" + (if guards.isEmpty then "" else detail)
      .mkString

  def reason(plan: Plan): String =
    selection(plan) match
      case None => s"otherwise line ${plan.fallbackAt.line}"
      case Some(Cell.Selection(rule, _)) =>
        val branch = if route.state.isEmpty then "start" else if matches(rule) then "on" else "else"
        s"$branch line ${rule.at.line}"

private[vow] object Examples:
  def outputs(rule: Rule): List[Construct] =
    (rule.result :: rule.alternative.toList).flatMap:
      case Action.Reject(_)            => Nil
      case Action.Move(next, requests) => next :: requests

  private def atoms(rule: Rule): List[Atom] =
    (rule.checks.flatMap(t => List(t.left, t.right)) ++ outputs(rule).flatMap(_.args)).flatMap(
      _.parts
    )

  def ordered(plan: Plan): Set[Domain] =
    plan.rules.flatMap: rule =>
      val selectors = outputs(rule).flatMap(_.args).collect { case Atom.Select(t, _, _) => t }
      (rule.checks ++ selectors).collect:
        case Test(Atom.Slot(i), op, Atom.Slot(_)) if op != Comparison.Eq && op != Comparison.Ne =>
          plan.schema.domains(rule.route.fields(i).kind)
    .toSet

  def pivots(plan: Plan): List[Int] =
    plan.rules.flatMap(atoms).collect { case Atom.Number(n) => n }.distinct.sorted

  def calculated(plan: Plan): Set[String] =
    plan.rules.flatMap(atoms).collect { case Atom.Calculate(kind, _, _, _, _, _) => kind }.toSet

  // Within an open interval, at most width distinct values can be observed at once.
  private def range(lo: Int, hi: Int, width: Int, pivots: List[Int]): Axis =
    val cuts = pivots.filter(n => lo <= n && n <= hi).map(_.toLong)
    val intervals = (lo.toLong - 1 :: cuts).zip(cuts :+ (hi.toLong + 1)).map: (left, right) =>
      val end = math.min(right, left + 1 + width)
      (left + 1, end, Option.when(right <= hi)(right.toInt))
    val size = intervals.map((start, end, last) => end - start + last.size).sum
    Axis(
      size,
      () =>
        intervals.iterator.flatMap: (start, end, last) =>
          Iterator.iterate(start)(_ + 1).takeWhile(_ < end).map(v => Scalar.Number(v.toInt)) ++
            last.iterator.map(Scalar.Number.apply)
    )

  type Coverage = Map[Route, Vector[Cell]]

  def inputs(plan: Plan, solved: Coverage = Map.empty): Inputs =
    new Inputs(plan.schema, plan.activeRoutes, pivots(plan), calculated(plan), solved)

  final class Inputs(
      schema: Schema,
      active: Set[Route],
      pivots: List[Int],
      exact: Set[String],
      solved: Coverage = Map.empty
  ):
    val defaults: Long = (schema.states.size.toLong + 1) * schema.inputs.size - active.size

    def space(route: Route): Space =
      new Space(route, schema, pivots, exact, witnesses = solved.get(route).filter(_.nonEmpty))

    val routes: List[Route] = active.toList.sortBy(_.label)

    def spaces: List[Space] =
      routes.map(space)

    // Keep small generated suites independent of the solver's choice of witnesses.
    def forTests(coverage: Coverage, budget: Int): Inputs =
      if coverage.isEmpty || spaces.map(_.size).sum <= budget then this
      else new Inputs(schema, active, pivots, exact, coverage)

    def testCases: Iterator[Cell] =
      schema.routes.iterator.flatMap: route =>
        val rows = space(route).cells
        if active(route) then rows else rows.take(1)

  final private case class Axis(size: BigInt, elements: () => Iterator[Scalar])

  final case class Support(width: Domain => Int, exact: Set[Domain], moments: Vector[Scalar])

  final class Space(
      val route: Route,
      schema: Schema,
      pivots: List[Int],
      exact: Set[String] = Set.empty,
      support: Option[Support] = None,
      witnesses: Option[Vector[Cell]] = None
  ):
    private def axis(name: String, count: Int): Axis =
      def axisOf(values: Vector[Scalar]): Axis =
        Axis(values.size, () => values.iterator)
      val domain = schema.domains(name)
      val width  = support.fold(count)(_.width(domain))
      domain match
        case Domain.Instant =>
          axisOf(support.fold[Vector[Scalar]](Vector.tabulate(count)(i => Scalar.Moment(i.toLong)))(
            _.moments
          ))
        case Domain.Key             => axisOf(Vector.tabulate(width)(Scalar.Key.apply))
        case Domain.Choice(members) => axisOf(members.map(Scalar.Member.apply))
        case Domain.Series(items, max, _) =>
          def rows(length: Int): Iterator[Vector[String]] =
            if length == 0 then Iterator.single(Vector.empty)
            else rows(length - 1).flatMap(prefix => items.iterator.map(prefix :+ _))
          val lengths = 0 to max
          Axis(
            lengths.map(n => BigInt(items.length).pow(n)).sum,
            () => lengths.iterator.flatMap(rows).map(Scalar.Items.apply)
          )
        case Domain.Range(low, high, _) if exact(name) || support.exists(_.exact(domain)) =>
          Axis(
            BigInt(high) - low + 1,
            () =>
              Iterator.iterate(low.toLong)(_ + 1).takeWhile(_ <= high).map(n =>
                Scalar.Number(n.toInt)
              )
          )
        case Domain.Range(low, high, _) =>
          range(low, high, width, pivots)

    private lazy val choices =
      route.fields.groupMapReduce(_.kind)(_ => 1)(_ + _).map((name, count) =>
        name -> axis(name, count)
      )
    private lazy val axes = route.fields.map(f => choices(f.kind))
    val size: BigInt =
      witnesses.fold(axes.foldLeft(BigInt(1))((n, a) => n * a.size))(cells => BigInt(cells.size))

    def cells: Iterator[Cell] =
      witnesses.fold(product)(_.iterator)

    private def product: Iterator[Cell] =
      axes.foldLeft(Iterator.single(Vector.empty[Scalar])) { (rows, axis) =>
        rows.flatMap(row => axis.elements().map(row :+ _))
      }.map(new Cell(route, _))
