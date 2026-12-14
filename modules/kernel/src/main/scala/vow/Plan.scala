package vow

enum Domain derives CanEqual:
  case Key
  case Range(low: Int, high: Int)

final case class Field(name: String, kind: String) derives CanEqual
final case class Shape(name: String, fields: Vector[Field], owner: Option[String] = None)
    derives CanEqual
final case class Route(state: Option[Shape], input: Shape) derives CanEqual:
  def fields: Vector[Field] =
    state.toVector.flatMap(_.fields) ++ input.fields

  def label: String =
    state.fold("start")(_.name) + " / " + input.name

enum Atom derives CanEqual:
  case Slot(index: Int)
  case Number(value: Int)

enum Comparison(val symbol: String) derives CanEqual:
  case Eq extends Comparison("==")
  case Ne extends Comparison("!=")
  case Lt extends Comparison("<")
  case Le extends Comparison("<=")
  case Gt extends Comparison(">")
  case Ge extends Comparison(">=")

  def holds(left: Int, right: Int): Boolean =
    this match
      case Eq => left == right
      case Ne => left != right
      case Lt => left < right
      case Le => left <= right
      case Gt => left > right
      case Ge => left >= right

final case class Test(left: Atom, op: Comparison, right: Atom)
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
    expectation: Boolean
)

final case class Schema(
    key: String,
    domains: Map[String, Domain],
    states: List[Shape],
    inputs: List[Shape],
    requests: List[Shape],
    aliases: Map[String, String] = Map.empty
):
  def routes: List[Route] =
    (None :: states.map(Some(_))).flatMap(s => inputs.map(Route(s, _)))

final class Plan private[vow] (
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
    val dependencies: List[Modules.Pin]
):
  private val byRoute = rules.groupBy(_.route)

  def rulesFor(route: Route): List[Rule] =
    byRoute.getOrElse(route, Nil)
