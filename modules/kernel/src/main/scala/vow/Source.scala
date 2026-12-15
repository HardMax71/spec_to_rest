package vow

final case class Position(line: Int, column: Int) derives CanEqual
final case class Problem(code: String, at: Position, message: String, hint: String = "")
final case class Name(text: String, at: Position):
  def error(code: String, message: String, hint: String = ""): Problem =
    Problem(code, at, message, hint)

object Source:
  final case class Participant(file: Name, actor: Name, finish: List[Name])
  final case class Link(sender: Name, output: Name, receiver: Name, input: Name)
  final case class Injection(actor: Name, event: Pattern)
  final case class Capacity(name: Name, size: Name, holders: List[Name])
  final case class Formula(name: Name, children: List[Formula] = Nil, index: Option[Name] = None)
  final case class Assertion(count: Option[Name], formula: Formula, text: String)
  final case class Network(
      edition: Name,
      name: Name,
      actors: List[Participant],
      links: List[Link],
      forbidden: List[List[Name]],
      capacities: List[Capacity],
      inlets: List[(Name, Name)],
      offers: List[Injection],
      assertions: List[Assertion]
  )
  final case class Selection(member: Name, local: Name)
  final case class Import(module: Name, version: Name, selections: List[Selection])
  final case class Library(
      edition: Name,
      module: Name,
      version: Name,
      imports: List[Import],
      domains: List[Domain],
      ports: List[Port],
      digest: String
  )
  enum Definition derives CanEqual:
    case Key
    case Instant
    case Range(low: Name, high: Name)
    case Fixed(low: Name, high: Name)
    case Series(members: List[Name], length: Option[Name])
    case Choice(members: List[Name])
  final case class Domain(name: Name, definition: Definition)
  final case class Variant(name: Name, fields: List[(Name, Name)])
  final case class Port(name: Name, input: Boolean, variants: List[Variant])
  enum Expression:
    case Calculate(left: Name, operator: Name, right: Name)
    case Select(test: Test, yes: Name, no: Name)
  final case class Pattern(
      name: Name,
      entries: List[(Name, Name)],
      expressions: Map[String, Expression] = Map.empty
  )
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
  final case class Entry(input: Pattern, expected: Option[Action])
  final case class Journal(duty: Name, key: Name, amender: Name, corrector: Name, reverser: Name)
  enum Command:
    case Receive(event: Pattern)
    case Amend(actor: Name, amount: Name)
    case Correct(actor: Name, target: Name, amount: Name)
    case Reverse(actor: Name, target: Name)

  final case class Post(id: Name, revision: Name, command: Command, expected: Option[Action])
  final case class Fixture(name: Name, value: Name)
  final case class Trace(
      initial: Option[Pattern],
      entries: List[Entry],
      posts: List[Post] = Nil,
      fixtures: List[Fixture] = Nil
  )
  final case class Policy(name: Name, params: List[(Name, Name)], output: Name, body: ChoiceTree)
  final case class ChoiceTree(subject: Name, arms: List[(List[Name], Either[Name, ChoiceTree])])
  final case class Dispatch(subject: Name, args: List[Name], answers: List[(List[Name], Action)])
  final case class Decision(
      input: Pattern,
      matching: List[Name],
      mismatch: Name,
      required: List[Test],
      refusal: Option[Name],
      branches: List[(Name, List[Test], Action)],
      other: Option[(Name, Action)],
      dispatch: Option[Dispatch]
  )
  final case class Block(
      state: Pattern,
      handlers: List[Handler],
      peers: List[Pattern] = Nil,
      decisions: List[Decision] = Nil
  )
  enum Group(val label: String) derives CanEqual:
    case State   extends Group("state")
    case Input   extends Group("source")
    case Request extends Group("sink")

  final case class Mapping(group: Group, before: Pattern, after: Pattern)
  final case class Migration(
      edition: Name,
      module: Name,
      previous: Name,
      current: Name,
      process: Name,
      mappings: List[Mapping],
      digest: String
  )

  final case class Deadline(
      due: Name,
      inclusive: Boolean,
      clock: Name,
      reading: Name,
      overdue: Name,
      stamp: Name,
      timely: Name,
      late: Name
  )

  final case class Partial(report: Name, balance: Name, total: Name)
  final case class Compensation(name: Name, proof: Name, target: Name)
  final case class Cancellation(
      origin: Option[Name],
      release: Name,
      target: Name,
      compensation: Option[Compensation]
  )

  final case class Commitment(
      name: Name,
      origin: Option[Name],
      trigger: Name,
      terms: List[Name],
      pending: List[Name],
      receipt: Name,
      deadline: Option[Deadline],
      partial: Option[Partial],
      fulfilled: Option[Name],
      cancellation: Option[Cancellation]
  )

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
      fallback: Name,
      examples: List[(Name, Trace)],
      digest: String,
      imports: List[Import],
      commitments: List[Commitment],
      journal: Option[Journal],
      fixed: List[(Name, Name)] = Nil,
      policies: List[Policy] = Nil
  )
