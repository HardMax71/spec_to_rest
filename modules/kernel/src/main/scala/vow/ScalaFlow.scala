package vow

import vow.ScalaTarget.Module
import vow.ScalaTarget.Names
import vow.ScalaTarget.Renderer
import vow.ScalaTarget.fieldName
import vow.ScalaTarget.tag

final private[vow] class ScalaFlow(flow: Flow, digest: String):
  private val actors = flow.actors.toList.sortBy(_._1)
  private val name   = flow.name.text + "Flow"
  private val ids    = actors.map(_._1)

  def emit(testsOnly: Boolean, budget: Int): List[Module] =
    val checks = new FlowChecks(flow, name, digest).emit(budget)
    if testsOnly then List(checks)
    else List(Module(name + ".scala", "package vow.generated.flows\n\n" + definition(name)), checks)

  private def call(shape: Shape, args: Vector[String]): String =
    tag(shape) + (if args.isEmpty then "" else args.mkString("(", ", ", ")"))

  private def literal(names: Names, record: Record): String =
    val args = record.shape.fields.zip(record.values).map: (field, scalar) =>
      scalar match
        case Scalar.Items(items)    => names.items(field.kind, items, "")
        case Scalar.Member(member)  => names.typeName(field.kind) + "." + member
        case Scalar.Number(n)       => n.toString
        case Scalar.Moment(n)       => s"${n}L"
        case Scalar.Key(i)          => "\"" + flow.keys(i) + "\""
        case Scalar.Invalid(reason) => reason
    "Event." + call(record.shape, args)

  private def declarations(id: String, actor: Flow.Actor): List[String] =
    val owner = "P_" + id
    s"  object $owner:" :: new Renderer(actor.plan, owner).body.flatMap(_.split("\n")).map(line =>
      if line.isEmpty then "" else "  " + line
    )

  private def participant(id: String, actor: Flow.Actor): String =
    val plan  = actor.plan
    val owner = "P_" + id
    val names = new Names(plan, owner)
    val body  = declarations(id, actor)
    val external = plan.schema.inputs.map: shape =>
      val matching = flow.offers.filter(m => m.actor == id && m.data.shape == shape)
      val allowed = if flow.open(id -> shape) then "true"
      else if matching.isEmpty then "false"
      else matching.map(m => "input == " + literal(names, m.data)).mkString(" || ")
      val pattern = if shape.fields.isEmpty then "" else "_: "
      s"        case ${pattern}Event.${tag(shape)} => $allowed"
    val channels = flow.links.toList.sortBy((src, _) => (src._1, src._2.name)).collect:
      case ((sender, request), (target, input)) if target == id && input.fields.nonEmpty =>
        // The linker checked domain identity and field names, including reordering.
        val args = input.fields.map: field =>
          val src = "r." + fieldName(field)
          if sender == target then src
          else
            plan.schema.domains(field.kind) match
              case Domain.Choice(_) => s"${names.typeName(field.kind)}.fromOrdinal($src.ordinal)"
              case Domain.Series(_, _, _) =>
                s"$src.map(x => ${names.itemName(field.kind)}.fromOrdinal(x.ordinal))"
              case _ => src
        s"    def from_${sender}_${tag(request)}(r: P_$sender.Request.${tag(request)}): Event =\n      Event.${call(input, args)}"
    (body ++ List(
      "",
      "    def allows(input: Event): Boolean =",
      "      input match"
    ) ++ external ++ channels).mkString("\n")

  private def stateIs(id: String, state: String, variable: String): String =
    val shape = flow.actors(id).plan.schema.states.find(_.name == state)
    if shape.exists(_.fields.isEmpty) then s"$variable.s_$id.contains(P_$id.State.$state)"
    else if flow.actors(id).plan.schema.states.size == 1 then s"$variable.s_$id.nonEmpty"
    else s"$variable.s_$id.exists { case _: P_$id.State.$state => true; case _ => false }"

  private def finished(id: String, actor: Flow.Actor): String =
    val tests = actor.finish.toList.sorted.map(stateIs(id, _, "state"))
    if tests.isEmpty then "false" else tests.mkString("(", " || ", ")")

  private def destination(id: String, request: Shape, target: String, event: Shape): String =
    val linked = if event.fields.isEmpty then "Event." + tag(event)
    else s"from_${id}_${tag(request)}(r)"
    s"Event.To_$target(P_$target.$linked)"

  private def publisher(id: String, plan: Plan): String =
    val journal = s"P_$id.Journal"
    val routes = plan.schema.requests.map: request =>
      val (to, event) = flow.links(id -> request)
      val prefix      = if request.fields.isEmpty then "" else "r: "
      s"        case ${prefix}P_$id.Request.${tag(request)} => ${destination(id, request, to, event)}"
    s"""  def post_$id(book: $journal.Book, previous: State, post: $journal.Input): Either[String, ($journal.Book, Transition)] =
       |    def route(request: P_$id.Request): Event =
       |      request match
       |${routes.mkString("\n")}
       |    def applyAll(requests: List[P_$id.Request]): Either[String, Transition] =
       |      val start = Transition(previous, usage(previous, previous), Nil)
       |      requests.foldLeft[Either[String, Transition]](Right(start)): (result, request) =>
       |        for
       |          prior <- result
       |          step <- decide(prior.next, route(request)).left.map(_.toString)
       |        yield Transition(step.next, usage(previous, step.next), prior.requests ++ step.requests)
       |    for
       |      updated <- book.append(post)
       |      entry <- updated.entries.lastOption.toRight("Missing journal entry")
       |      transition <- applyAll(entry.requests)
       |    yield (updated, transition)
       |""".stripMargin

  private def dispatch(id: String, actor: Flow.Actor): String =
    val routes = actor.plan.schema.requests.map: request =>
      val each    = "P_" + id + ".Request." + tag(request)
      val pattern = if request.fields.isEmpty then each else "r: " + each
      val result = flow.links.get(id -> request) match
        case Some((target, event)) =>
          "Left(" + destination(id, request, target, event) + ")"
        case None =>
          val value = if request.fields.isEmpty then each else "r"
          s"Right(Request.From_$id($value))"
      s"                case $pattern => $result"
    val child = if routes.isEmpty then "Nil"
    else
      "requests.map {\n" + routes.mkString("\n") + "\n              }"
    val outputs = if routes.isEmpty then "_" else "requests"
    s"""      case Event.To_$id(input) =>
       |        if ${finished(id, actor)} then Left("$id is finished")
       |        else
       |          P_$id.decide(state.s_$id, input) match
       |            case P_$id.Decision.Reject(reason) => Left("$id: " + reason)
       |            case P_$id.Decision.Commit(next, $outputs) =>
       |              val routed: List[Either[Event, Request]] = $child
       |              Right((state.copy(s_$id = Some(next)), routed))""".stripMargin

  private def variants(group: String, prefix: String, selected: List[String]): String =
    if selected.isEmpty then s"  sealed trait $group derives CanEqual"
    else
      val rows = selected.map(id => s"    case ${prefix}_$id(value: P_$id.$group)")
      (s"  enum $group derives CanEqual:" :: rows).mkString("\n")

  def definition(objectName: String): String =
    val journals = flow.journals.toList.sortBy(_._1).map: (id, actor) =>
      declarations(id, actor).mkString("\n") + "\n\n" + publisher(id, actor.plan)
    val parts  = (actors.map(participant) ++ journals).mkString("\n\n")
    val fields = ids.map(id => s"s_$id: Option[P_$id.State] = None").mkString(",\n      ")
    val senders = actors.collect:
      case (id, actor) if actor.plan.schema.requests.exists(r => !flow.links.contains(id -> r)) =>
        id
    val duties = actors.collect:
      case (id, actor) if actor.plan.commitments.nonEmpty => id
    val pending =
      duties.map(id => s"state.s_$id.toList.flatMap(P_$id.pending).map(Commitment.By_$id.apply)")
    val outstanding = if pending.isEmpty then "Nil" else pending.mkString(" ++\n      ")
    val admission =
      ids.map(id => s"      case Event.To_$id(value) => P_$id.allows(value)").mkString("\n")
    val dispatches = actors.map(dispatch).mkString("\n")
    val blocked = flow.banned.map: group =>
      group.map((id, shape) => stateIs(id, shape, "state")).mkString("(", " && ", ")")
    val forbidden = if blocked.isEmpty then "false" else blocked.mkString(" ||\n      ")
    val resources = flow.capacities.map: c =>
      def count(variable: String): String =
        c.holders.toList.sorted.map((id, state) =>
          s"(if ${stateIs(id, state, variable)} then 1 else 0)"
        ).mkString(" + ")
      s"""Resource("${c.name}", ${c.size}, ${count("before")}, ${count("after")})"""
    val guards = resources.mkString("List(", ",\n      ", ")")
    s"""object $objectName:
       |  val model: String = "$digest"
       |
       |$parts
       |
       |  final case class State(
       |      $fields
       |  ) derives CanEqual
       |
       |${variants("Event", "To", ids)}
       |
       |${variants("Request", "From", senders)}
       |
       |${variants("Commitment", "By", duties)}
       |
       |  def pending(state: State): List[Commitment] =
       |    $outstanding
       |
       |  def finished(state: State): Boolean =
       |    ${actors.map(finished).mkString(" &&\n      ")}
       |
       |  final case class Resource(name: String, limit: Int, before: Int, after: Int) derives CanEqual:
       |    def reserve(used: Int): Option[Int] =
       |      val others = used.toLong - before
       |      Option.when(before >= 0 && after >= 0 && others >= 0 && used <= limit &&
       |        others + after <= limit)((others + after).toInt)
       |
       |  final case class Transition(next: State, resources: List[Resource], requests: List[Request]) derives CanEqual:
       |    def commitments: List[Commitment] =
       |      pending(next)
       |
       |    def reserve(totals: Map[String, Int]): Option[Map[String, Int]] =
       |      resources.foldLeft(Option(totals)): (prior, r) =>
       |        for
       |          counts <- prior
       |          used <- counts.get(r.name)
       |          nextCount <- r.reserve(used)
       |        yield counts.updated(r.name, nextCount)
       |
       |  def usage(before: State, after: State): List[Resource] =
       |    $guards
       |
       |  private def forbidden(state: State): Boolean =
       |    $forbidden
       |
       |  def allows(input: Event): Boolean =
       |    input match
       |$admission
       |
       |  private def dispatch(state: State, event: Event): Either[String, (State, List[Either[Event, Request]])] =
       |    event match
       |$dispatches
       |
       |  enum Failure(val code: String) derives CanEqual:
       |    case Rejected(reason: String) extends Failure("REJECT")
       |    case OutsideFlow extends Failure("V402")
       |    case BudgetExhausted extends Failure("V403")
       |    case InvalidState(reason: String) extends Failure("V404")
       |    case LinkedRejection(reason: String) extends Failure("V405")
       |
       |  def decide(previous: State, input: Event, budget: Int = ${Verify.DefaultBudget}): Either[Failure, Transition] =
       |    import scala.collection.immutable.Queue
       |
       |    @scala.annotation.tailrec
       |    def deliver(state: State, queue: Queue[Event], work: List[Request], left: Int): Either[Failure, Transition] =
       |      queue.dequeueOption match
       |        case None =>
       |          val resources = usage(previous, state)
       |          if forbidden(state) then Left(Failure.InvalidState("Forbidden state"))
       |          else if resources.exists(r => r.after > r.limit) then Left(Failure.InvalidState("Capacity exceeded"))
       |          else Right(Transition(state, resources, work.reverse))
       |        case Some(_) if left <= 0 => Left(Failure.BudgetExhausted)
       |        case Some((event, rest)) =>
       |          dispatch(state, event) match
       |            case Left(reason) if left == budget => Left(Failure.Rejected(reason))
       |            case Left(reason) => Left(Failure.LinkedRejection(reason))
       |            case Right((next, routed)) =>
       |              val (linked, external) = routed.partitionMap(identity)
       |              deliver(next, rest.enqueueAll(linked), external.reverse ::: work, left - 1)
       |
       |    if !allows(input) then Left(Failure.OutsideFlow)
       |    else deliver(previous, Queue(input), Nil, budget)
       |""".stripMargin
