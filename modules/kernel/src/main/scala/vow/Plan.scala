package vow

import vow.isabelle.DecisionCore as Core

enum Domain derives CanEqual:
  case Key
  case Instant
  case Range(low: Int, high: Int, scale: Int = 0)
  case Series(members: Vector[String], max: Int, optional: Boolean)
  case Choice(members: Vector[String])

  def describe: String =
    this match
      case Instant             => "instant"
      case Key                 => "key"
      case Range(low, high, 0) => s"Int[$low..$high]"
      case Range(low, high, scale) =>
        s"decimal[${Numbers.render(low, scale)}..${Numbers.render(high, scale)}]"
      case Series(items, _, true)  => items.mkString("optional[", " | ", "]")
      case Series(items, n, false) => items.mkString("sequence[", " | ", s", $n]")
      case Choice(members)         => members.mkString(" | ")

enum Scalar derives CanEqual:
  case Items(names: Vector[String])
  case Invalid(reason: String)
  case Moment(millis: Long)
  case Number(value: Int)
  case Key(index: Int)
  case Member(name: String)

final case class Field(name: String, kind: String) derives CanEqual
final case class Shape(name: String, fields: Vector[Field], owner: Option[String] = None)
    derives CanEqual:
  private[vow] lazy val positions: Map[Field, Int] = fields.zipWithIndex.toMap

final case class Route(state: Option[Shape], input: Shape) derives CanEqual:
  lazy val fields: Vector[Field] =
    state.fold(input.fields)(saved => saved.fields ++ input.fields)

  def label: String =
    state.fold("start")(_.name) + " / " + input.name

  private[vow] def reference(index: Int): String =
    val source = if index < state.fold(0)(_.fields.length) then "state" else "event"
    source + "." + fields(index).name

enum Arithmetic(val symbol: String, private[vow] val operator: Core.operator) derives CanEqual:
  case Add      extends Arithmetic("+", Core.Plus())
  case Subtract extends Arithmetic("-", Core.Minus())
  case Multiply extends Arithmetic("*", Core.Times())

  private[vow] def eval(left: Int, right: Int): Long =
    Core.eval_numeric(operator, BigInt(left), BigInt(right)).toLong

enum Atom derives CanEqual:
  case Call(policy: Policy, slots: Vector[Int])
  case Items(kind: String, names: Vector[String])
  case Select(test: Test, yes: Atom, no: Atom)
  case Calculate(kind: String, left: Atom, op: Arithmetic, right: Atom, low: Int, high: Int)
  case Slot(index: Int)
  case Number(value: Int)
  case Member(kind: String, name: String)

  private[vow] def parts: List[Atom] =
    this match
      case Select(t, yes, no)          => List(t.left, t.right, yes, no)
      case Calculate(_, a, _, b, _, _) => List(this, a, b)
      case _                           => List(this)

  private[vow] def read(values: Vector[Scalar]): Scalar =
    this match
      case Call(policy, slots) => policy(slots, values)
      case Items(_, names)     => Scalar.Items(names)
      case Select(t, yes, no)  => if t.matches(values) then yes.read(values) else no.read(values)
      case Calculate(kind, left, op, right, lo, hi) =>
        (left.read(values), right.read(values)) match
          case (Scalar.Number(a), Scalar.Number(b)) =>
            val result = op.eval(a, b)
            if result >= lo && result <= hi then Scalar.Number(result.toInt)
            else
              Scalar.Invalid(
                s"$a ${op.symbol} $b gives $result outside $kind ($lo..$hi) in storage units."
              )
          case _ => Scalar.Invalid(s"Expected numeric operands of type $kind.")
      case Slot(i)         => values(i)
      case Number(n)       => Scalar.Number(n)
      case Member(_, name) => Scalar.Member(name)

enum Comparison(val symbol: String) derives CanEqual:
  case Eq extends Comparison("==")
  case Ne extends Comparison("!=")
  case Lt extends Comparison("<")
  case Le extends Comparison("<=")
  case Gt extends Comparison(">")
  case Ge extends Comparison(">=")

  def holds(left: Scalar, right: Scalar): Boolean =
    def compare(a: Long, b: Long): Boolean =
      this match
        case Eq => a == b
        case Ne => a != b
        case Lt => a < b
        case Le => a <= b
        case Gt => a > b
        case Ge => a >= b
    (left, right) match
      case (Scalar.Moment(a), Scalar.Moment(b)) => compare(a, b)
      case (Scalar.Number(a), Scalar.Number(b)) => compare(a, b)
      case _                                    => (this == Eq && left == right) || (this == Ne && left != right)

final case class Test(left: Atom, op: Comparison, right: Atom) derives CanEqual:
  def matches(values: Vector[Scalar]): Boolean =
    op.holds(left.read(values), right.read(values))
final case class Construct(shape: Shape, args: Vector[Atom])
enum Action:
  case Reject(code: String)
  case Move(state: Construct, requests: List[Construct])

final case class Rule(
    at: Position,
    route: Route,
    tests: List[Test],
    result: Action,
    alternative: Option[Action],
    expectation: Boolean,
    bindings: Vector[String],
    owner: Option[Position] = None,
    unless: List[Test] = Nil
):
  private[vow] lazy val conditions = DecisionCompiler.guards(tests, unless)

  private[vow] def checks: List[Test] =
    tests ++ unless

final case class Schema(
    key: String,
    domains: Map[String, Domain],
    states: List[Shape],
    inputs: List[Shape],
    requests: List[Shape],
    aliases: Map[String, String] = Map.empty
):
  private[vow] lazy val orderedDomains = domains.toList.sortBy((kind, _) => kind)

  private[vow] def sampleKey(kind: String, index: Int): String =
    s"sample${aliases.getOrElse(kind, kind).replace(".", "")}${index + 1}"

  def routes: List[Route] =
    (None :: states.map(Some(_))).flatMap(s => inputs.map(Route(s, _)))

final class Plan private[vow] (
    private[vow] val source: Source.File,
    val module: Name,
    val version: Int,
    val process: String,
    val schema: Schema,
    val rules: List[Rule],
    val sources: Map[String, Name],
    val fallback: String,
    val fallbackAt: Position,
    private[vow] val scenarios: List[Scenario],
    val digest: String,
    val dependencies: List[Modules.Pin],
    private[vow] val commitments: List[Commitment],
    private[vow] val journal: Option[JournalPolicy],
    private[vow] val histories: List[Ledger.History],
    val fixed: List[Field],
    val policies: List[Policy]
):
  private val byRoute            = rules.groupBy(_.route)
  private[vow] lazy val compiled = DecisionCompiler.lower(rules)

  private[vow] val projections: List[Projection] =
    commitments.flatMap(_.projections)

  private[vow] def pinFor(kind: String): Option[Modules.Pin] =
    val separator = kind.lastIndexOf('.')
    if separator < 0 then None else dependencies.find(_.module == kind.take(separator))

  def commitmentCount: Int =
    projections.size

  private[vow] val activeRoutes: Set[Route] =
    rules.map(_.route).toSet ++ commitments.flatMap(_.requiredRoutes)

  def rulesFor(route: Route): List[Rule] =
    byRoute.getOrElse(route, Nil)
