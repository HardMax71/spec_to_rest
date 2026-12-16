package vow

final case class Position(line: Int, column: Int) derives CanEqual
final case class Problem(code: String, at: Position, message: String, hint: String = "")
final case class Name(text: String, at: Position):
  def error(code: String, message: String, hint: String = ""): Problem =
    Problem(code, at, message, hint)

object Source:
  final case class Participant(file: Name, actor: Name, finish: List[Name])
  final case class Link(sender: Name, output: Name, receiver: Name, input: Name)
  final case class Injection(actor: Name, event: Value)
  final case class StateRef(actor: Name, state: Name):
    def qualified: Name =
      actor.copy(text = actor.text + "." + state.text)
  final case class Inlet(actor: Name, event: Name)
  final case class Capacity(name: Name, size: Name, holders: List[StateRef])
  final case class Formula(name: Name, children: List[Formula] = Nil, index: Option[Name] = None)
  final case class Assertion(count: Option[Name], formula: Formula, text: String)
  final case class Network(
      edition: Name,
      name: Name,
      actors: List[Participant],
      links: List[Link],
      forbidden: List[List[StateRef]],
      capacities: List[Capacity],
      inlets: List[Inlet],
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
  final case class Field(name: Name, kind: Name)
  final case class Variant(name: Name, fields: List[Field])
  final case class Port(name: Name, input: Boolean, variants: List[Variant])
  enum Expression:
    case Value(name: Name)
    case Calculate(left: Name, operator: Name, right: Name)
    case Select(test: Test, yes: Name, no: Name)
  final case class Binding[+A](field: Name, value: A)
  final case class Pattern[+A](name: Name, entries: List[Binding[A]])
  type Input = Pattern[Name]
  type Value = Pattern[Expression]
  final case class Test(left: Name, op: Name, right: Name)
  enum Action:
    case Reject(reason: Name)
    case Move(state: Value, requests: List[Value])

  final case class Handler(
      input: Input,
      tests: List[Test],
      result: Action,
      alternative: Option[Action],
      expectation: Boolean
  )
  final case class Entry(input: Value, expected: Option[Action])
  final case class Journal(duty: Name, key: Name, amender: Name, corrector: Name, reverser: Name)
  enum Command:
    case Receive(event: Value)
    case Amend(actor: Name, amount: Name)
    case Correct(actor: Name, target: Name, amount: Name)
    case Reverse(actor: Name, target: Name)

  final case class Post(id: Name, revision: Name, command: Command, expected: Option[Action])
  final case class Fixture(name: Name, value: Name)
  final case class Trace(
      initial: Option[Value],
      entries: List[Entry],
      posts: List[Post] = Nil,
      fixtures: List[Fixture] = Nil
  )
  final case class Example(name: Name, trace: Trace)
  final case class Policy(name: Name, params: List[Field], output: Name, body: ChoiceTree)
  final case class Arm[A](labels: List[Name], result: A)
  final case class ChoiceTree(subject: Name, arms: List[Arm[Name | ChoiceTree]])
  final case class Answer(at: Name, result: Action)
  final case class Branch(at: Name, tests: List[Test], result: Action)
  final case class Requirement(tests: List[Test], refusal: Name)
  enum Answers:
    case Direct(answer: Answer)
    case Guarded(branches: List[Branch], otherwise: Option[Answer])
    case Dispatch(subject: Name, args: List[Name], answers: List[Arm[Action]])
  final case class Decision(
      input: Input,
      matching: List[Name],
      mismatch: Name,
      requirement: Option[Requirement],
      answers: Answers
  )
  final case class Block(
      state: Input,
      handlers: List[Handler],
      peers: List[Input] = Nil,
      decisions: List[Decision] = Nil
  )
  enum Group(val label: String) derives CanEqual:
    case State   extends Group("state")
    case Input   extends Group("source")
    case Request extends Group("sink")

  final case class Mapping(group: Group, before: Input, after: Value)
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
      examples: List[Example],
      digest: String,
      imports: List[Import],
      commitments: List[Commitment],
      journal: Option[Journal],
      fixed: List[Field] = Nil,
      policies: List[Policy] = Nil
  )
