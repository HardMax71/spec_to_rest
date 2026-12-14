package vow

final case class Position(line: Int, column: Int) derives CanEqual
final case class Problem(code: String, at: Position, message: String, hint: String = "")
final case class Name(text: String, at: Position):
  def error(code: String, message: String, hint: String = ""): Problem =
    Problem(code, at, message, hint)

object Source:
  final case class Domain(name: Name, limits: Option[(Name, Name)])
  final case class Variant(name: Name, fields: List[(Name, Name)])
  final case class Port(name: Name, input: Boolean, variants: List[Variant])
  final case class Pattern(name: Name, entries: List[(Name, Name)])
  final case class Test(left: Name, op: Name, right: Name)
  enum Action:
    case Reject(reason: Name)
    case Move(state: Pattern, requests: List[Pattern])

  final case class Handler(
      input: Pattern,
      tests: List[Test],
      result: Action,
      alternative: Option[Action],
      expectation: Boolean
  )
  final case class Block(state: Pattern, handlers: List[Handler])
  final case class File(
      edition: Name,
      module: Name,
      version: Name,
      domains: List[Domain],
      ports: List[Port],
      process: Name,
      key: Name,
      states: List[Variant],
      start: Handler,
      blocks: List[Block],
      fallback: Name
  )
