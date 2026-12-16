package vow

import vow.FlowNames.call
import vow.FlowNames.construct
import vow.FlowNames.indent
import vow.FlowNames.list
import vow.isabelle.DecisionCore.Branch

final private[vow] class FlowRules(api: FlowNames):
  private val flow         = api.flow
  private val linked       = api.links.ports.nonEmpty
  private val participants = api.actors.filter((id, _) => api.incoming(id).nonEmpty)
  private val single       = participants.size == 1

  private val messageType = if linked then "Event | Link" else "Event"

  def matches(id: String, state: String, variable: String): String =
    val group = api.states(id)
    val field = variable + "." + api.fields(id)
    val shape = group.shapes(state)
    if group.ports.size == 1 then s"$field.nonEmpty"
    else if shape.fields.isEmpty then s"$field.contains(${group.variant(id, shape)})"
    else s"$field.exists(_.${group.predicate(id, shape)})"

  def predicates(id: String, actor: Flow.Actor): String =
    val referenced = flow.banned.flatten ++ flow.capacities.flatMap(_.holders)
    val used = actor.finish ++ referenced.collect {
      case Flow.StateRef(owner, state) if owner == id => state
    }
    val group = api.states(id)
    group.ports.collect {
      case Flow.Port(_, shape)
          if group.ports.size > 1 && used(shape.name) && shape.fields.nonEmpty =>
        val tag   = group.tag(id, shape)
        val cases = FlowNames.cases(List(s"_: $tag" -> "true", "_" -> "false"))
        s"    def ${group.predicate(id, shape)}: Boolean =\n      this match\n" + indent(cases, 8)
    }.map("\n\n" + _).mkString

  def finished(id: String, actor: Flow.Actor): String =
    val tests = actor.finish.toList.sorted.map(matches(id, _, "state"))
    if tests.size == 1 then tests.head else tests.mkString("(", " ||\n      ", ")")

  private def offer(id: String, record: Record): String =
    val names = api.names(id)
    val args = record.shape.fields.zip(record.values).map: (field, scalar) =>
      scalar match
        case Scalar.Items(items)    => names.items(field.kind, items, "")
        case Scalar.Member(member)  => names.typeName(field.kind) + "." + member
        case Scalar.Number(n)       => n.toString
        case Scalar.Moment(n)       => s"${n}L"
        case Scalar.Key(i)          => "\"" + flow.keys(i) + "\""
        case Scalar.Invalid(reason) => reason
    api.events(id, record.shape, args)

  def allows: String =
    val cases = api.events.ports.map: port =>
      val id    = port.actor
      val shape = port.shape
      val name  = api.events.variant(id, shape)
      if shape.fields.isEmpty then s"      case $name => true"
      else if flow.open(port) then s"      case _: $name => true"
      else
        val allowed = flow.offers.collect {
          case Flow.Message(owner, record) if owner == id && record.shape == shape =>
            "input == " + offer(id, record)
        }.distinct.mkString(" ||\n")
        s"      case _: $name =>\n" + indent(allowed, 8)
    "  def allows(input: Event): Boolean =\n    input match\n" + cases.mkString("\n")

  private def answer(id: String, action: Action, make: Construct => Vector[String]): String =
    action match
      case Action.Reject(code) => s"""Left("$id: $code")"""
      case Action.Move(next, effects) =>
        val (inside, outside) = effects.partition(c => flow.links.contains(Flow.Port(id, c.shape)))
        val messages          = inside.map(c => api.linked(id, c.shape, make(c)))
        val work              = outside.map(c => api.requests(id, c.shape, make(c)))
        val state             = api.states(id)(id, next.shape, make(next))
        val args = List(s"move($state)") ++
          Option.when(messages.nonEmpty)("linked = " + list(messages)) ++
          Option.when(work.nonEmpty)("requests = " + list(work))
        "Right(" + call("Step", args) + ")"

  private def handler(id: String, actor: Flow.Actor): String =
    val incoming = api.incoming(id)
    val ports = incoming.map: (group, shape) =>
      val name = group.variant(id, shape)
      // A value pattern would compare a singleton with the entire Event | Link union.
      shape -> (if linked && shape.fields.isEmpty then s"_: $name.type" else name)
    .toMap
    val types = incoming.map: (group, shape) =>
      group.variant(id, shape) + (if shape.fields.isEmpty then ".type" else "")
    val inputType = if single then messageType else id + "Input"
    val union = if single then ""
    else
      val line = s"  private type $inputType = " + types.mkString(" | ")
      (if line.length <= 100 then line
       else
         s"  private type $inputType =\n    " + types.mkString(" |\n    ")
      ) + "\n\n"
    val states = api.states(id)
    val rows = actor.plan.compiled.filter:
      case Branch(route, _, _) =>
        ports.contains(route.input) && !route.state.exists(s => actor.finish(s.name))
    val branches = rows.map:
      case Branch(_, conditions, selection) =>
        val rule = selection.rule
        def pattern(bindings: Vector[String]): String =
          val count = rule.route.state.fold(0)(_.fields.size)
          val before = rule.route.state.fold("None"): shape =>
            "Some(" + states(id, shape, bindings.take(count)) + ")"
          val event = construct(ports(rule.route.input), bindings.drop(count))
          val pair  = s"$before, $event"
          if pair.length <= 81 then pair else s"$before,\n          $event"
        ScalaTarget.branch(
          conditions,
          selection.action,
          api.names(id),
          rule.bindings.map(ScalaTarget.binding),
          pattern
        )(
          answer(id, _, _)
        )
    val canMove = rows.exists:
      case Branch(_, _, selection) => selection.action match
          case Action.Move(_, _) => true
          case Action.Reject(_)  => false
    val move = if !canMove then ""
    else
      s"""    def move(next: ${states.group}): State =
         |      state.copy(${api.fields(id)} = Some(next))
         |
         |""".stripMargin
    val fallback = s"""Left("$id: ${actor.plan.fallback}")"""
    val body = if branches.isEmpty then "    else " + fallback
    else
      val cases = branches.mkString("\n") + s"\n      case _ => $fallback"
      s"    else\n      (state.${api.fields(id)}, input) match\n" + indent(cases)
    val method   = if single then "handle" else "handle" + id
    val handlers = rows.map { case Branch(_, _, selection) => selection.rule }
    val policies = api.names(id).policies(handlers).map(_ + "\n").mkString
    s"""$policies$union  private def $method(state: State, input: $inputType): Either[String, Step] =
       |${move}    if ${finished(id, actor)} then Left("$id is finished")
       |$body""".stripMargin

  private def dispatch: String =
    val cases = participants.map: (id, _) =>
      s"message: ${id}Input" -> s"handle$id(state, message)"
    s"""  private def handle(state: State, input: $messageType): Either[String, Step] =
       |    input match
       |${indent(FlowNames.cases(cases), 6)}""".stripMargin

  private def step: String =
    val messages = if linked then "      linked: List[Link] = Nil,\n" else ""
    s"""  final private case class Step(
       |      next: State,
       |${messages}      requests: List[Request] = Nil
       |  )""".stripMargin

  def decide: String =
    val start = if linked then
      "    else deliver(previous, previous, Queue(input), Nil, budget)"
    else
      """    else if budget <= 0 then Left(Failure.BudgetExhausted)
        |    else
        |      handle(previous, input) match
        |        case Left(reason) => Left(Failure.Rejected(reason))
        |        case Right(step) => complete(previous, step.next, step.requests)""".stripMargin
    s"""  def decide(
       |      previous: State,
       |      input: Event,
       |      budget: Int = ${Verify.DefaultBudget}
       |  ): Either[Failure, Transition] =
       |    if !allows(input) then Left(Failure.OutsideFlow)
       |$start""".stripMargin

  private def delivery: String =
    """  @scala.annotation.tailrec
      |  private def deliver(
      |      previous: State,
      |      state: State,
      |      queue: Queue[Event | Link],
      |      work: List[Request],
      |      remaining: Int
      |  ): Either[Failure, Transition] =
      |    queue.dequeueOption match
      |      case None                      => complete(previous, state, work.reverse)
      |      case Some(_) if remaining <= 0 => Left(Failure.BudgetExhausted)
      |      case Some((input, rest)) =>
      |        handle(state, input) match
      |          case Left(reason) =>
      |            input match
      |              case _: Event => Left(Failure.Rejected(reason))
      |              case _: Link  => Left(Failure.LinkedRejection(reason))
      |          case Right(step) =>
      |            val pending  = rest.enqueueAll(step.linked)
      |            val requests = step.requests.reverse ::: work
      |            deliver(previous, step.next, pending, requests, remaining - 1)""".stripMargin

  def implementation: List[String] =
    List(step) ++ participants.map(handler) ++ Option.unless(single)(dispatch) ++
      Option.when(linked)(delivery)
