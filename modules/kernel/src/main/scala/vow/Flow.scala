package vow

import cats.syntax.all.*
import vow.Resolve.orDiagnostics

import scala.annotation.tailrec
import scala.collection.immutable.Queue
import scala.collection.mutable

private[vow] object Flow:
  type State = Map[String, Record]
  final case class Port(actor: String, shape: Shape) derives CanEqual:
    def label: String =
      actor + "." + shape.name

  final case class Message(actor: String, data: Record) derives CanEqual:
    def port: Port =
      Port(actor, data.shape)

  final case class Input(message: Message, labels: Vector[String])

  final case class Connection(target: Port, fieldOrder: Vector[Int]):
    def arrange[A](values: Vector[A]): Vector[A] =
      fieldOrder.map(values)

    def deliver(request: Record): Message =
      Message(target.actor, Record(target.shape, arrange(request.values)))

  final case class StateRef(actor: String, state: String) derives CanEqual:
    def active(saved: State): Boolean =
      saved.get(actor).exists(_.shape.name == state)
    def label: String =
      actor + "." + state

  final case class Capacity(name: String, size: Int, holders: Set[StateRef]):
    def usage(state: State): Int =
      holders.count(_.active(state))

  final case class Module(checked: Verify.Checked, fingerprint: String)
  final case class Actor(plan: Plan, finish: Set[String], fingerprint: String)
  final case class Step(state: State, outgoing: List[Message], cost: Int)
  final case class Failure(code: String, detail: String, cost: Int)

  def link(spec: Source.Network, modules: Map[String, Module]): Either[List[Problem], Flow] =
    new Linker(spec, modules).resolve()

  final private class Linker(spec: Source.Network, modules: Map[String, Module]):
    private type Result[A] = Either[List[Problem], A]

    private def failure(at: Name, text: String): List[Problem] =
      List(at.error("V401", text))

    private def unique(names: List[Name]): Result[Unit] =
      Resolve.unique(names).orDiagnostics

    private def participant(source: Source.Participant): Result[(String, Actor)] =
      val id     = source.actor
      val finish = source.finish.map(_.text).toSet
      for
        module <-
          modules.get(source.file.text).toRight(failure(id, s"Unknown participant '${id.text}'."))
        plan = module.checked.plan
        _   <- unique(source.finish)
        _   <- Either.cond(module.checked.proved, (), module.checked.unresolved)
        _ <- Either.cond(
               plan.journal.isDefined == finish.isEmpty,
               (),
               failure(
                 id,
                 if plan.journal.isDefined then
                   "Use 'journal' instead of 'finish' for a journal source."
                 else "Expected a receipt journal. Use 'finish' for an ordinary participant."
               )
             )
        _ <- source.finish.traverse_(state => known(plan, id, state))
        _ <- Either.cond(
               !plan.projections.exists(duty =>
                 duty.pending.keys.exists(shape => finish(shape.name))
               ),
               (),
               failure(id, "A finish state still has a pending commitment.")
             )
      yield id.text -> Actor(plan, finish, module.fingerprint)

    private def known(plan: Plan, id: Name, state: Name): Result[Unit] =
      Either.cond(
        plan.journal.isEmpty && plan.schema.states.exists(_.name == state.text),
        (),
        failure(state, s"Unknown state ${id.text}.${state.text}.")
      )

    def resolve(): Result[Flow] =
      for
        _ <- Either.cond(
               spec.edition.text == "1",
               (),
               failure(spec.edition, "Use edition 1 for a flow.")
             )
        _      <- unique(spec.actors.map(_.actor))
        actors <- spec.actors.traverse(participant)
        flow   <- new Network(actors.toMap).resolve()
      yield flow

    final private class Network(actors: Map[String, Actor]):
      private val (journals, participants) =
        actors.partition((_, actor) => actor.plan.journal.isDefined)
      private val ids = mutable.LinkedHashMap.empty[String, Int]

      private def lookup(id: Name): Result[Plan] =
        actors.get(id.text).map(_.plan).toRight(failure(id, s"Unknown participant '${id.text}'."))

      private def state(ref: Source.StateRef): Result[StateRef] =
        lookup(ref.actor).flatMap: plan =>
          known(plan, ref.actor, ref.state).as(StateRef(ref.actor.text, ref.state.text))

      private def input(actor: Name, event: Name): Result[Port] =
        lookup(actor).flatMap: plan =>
          val inputs = if plan.journal.isDefined then Nil else plan.schema.inputs
          inputs.find(_.name == event.text).map(Port(actor.text, _)).toRight(
            failure(event, s"Unknown source ${actor.text}.${event.text}.")
          )

      private def connect(link: Source.Link): Result[(Port, Connection)] =
        val sender = link.sender.text
        for
          from <- lookup(link.sender)
          output <- from.schema.requests.find(_.name == link.output.text).toRight(
                      failure(link.output, s"Unknown sink $sender.${link.output.text}.")
                    )
          source  = Port(sender, output)
          target <- input(link.receiver, link.input)
          connection <-
            wire(source, target).toRight(failure(
              link.input,
              "Link fields must have matching names and types. Import shared types from the same pinned library."
            ))
        yield source -> connection

      private def wire(source: Port, target: Port): Option[Connection] =
        val sender   = actors(source.actor).plan
        val receiver = actors(target.actor).plan
        def compatible(field: Field): Boolean =
          val shared = source.actor == target.actor ||
            sender.pinFor(field.kind).exists(receiver.dependencies.contains)
          shared && sender.schema.domains(field.kind) == receiver.schema.domains(field.kind)
        val fields = target.shape.fields
        if fields.size != source.shape.fields.size then None
        else
          fields.traverse(source.shape.positions.get)
            .filter(_ => fields.forall(compatible))
            .map(order => Connection(target, order))

      private def capacity(source: Source.Capacity): Result[Capacity] =
        def holder(ref: Source.StateRef): Result[StateRef] =
          state(ref).flatMap: resolved =>
            Either.cond(
              !participants(resolved.actor).finish(resolved.state),
              resolved,
              failure(ref.qualified, "A final state cannot keep a shared resource.")
            )
        for
          size <- source.size.text.toIntOption.filter(_ > 0).toRight(
                    failure(source.size, "Capacity must be a positive 32-bit integer.")
                  )
          _       <- unique(source.holders.map(_.qualified))
          holders <- source.holders.traverse(holder)
        yield Capacity(source.name.text, size, holders.toSet)

      private def journalLinks(links: Map[Port, Connection], open: Set[Port]): Result[Unit] =
        spec.actors.filter(p => journals.contains(p.actor.text)).traverse_ { source =>
          val id       = source.actor.text
          val requests = journals(id).plan.schema.requests
          val connected = requests.forall(request =>
            links.get(Port(id, request)).exists(link => open(link.target))
          )
          Either.cond(
            requests.nonEmpty && connected,
            (),
            failure(source.actor, "Link every journal request to an accepted downstream event.")
          )
        }

      private def offer(item: Source.Injection): Result[Message] =
        lookup(item.actor).flatMap: plan =>
          val reader = new Scenario.Reader(plan.schema, ids)
          reader.record(item.event, plan.schema.inputs, "source event").orDiagnostics
            .map(Message(item.actor.text, _))

      def resolve(): Result[Flow] =
        for
          _ <- Either.cond(
                 participants.nonEmpty,
                 (),
                 failure(spec.name, "A journal needs a downstream participant.")
               )
          _ <- unique(spec.links.map(link =>
                 link.output.copy(text = link.sender.text + "." + link.output.text)
               ))
          links <- spec.links.traverse(connect).map(_.toMap)
          banned <- spec.forbidden.traverse: terms =>
                      unique(terms.map(_.actor)) *> terms.traverse(state)
          _          <- unique(spec.capacities.map(_.name))
          capacities <- spec.capacities.traverse(capacity)
          open       <- spec.inlets.traverse(inlet => input(inlet.actor, inlet.event)).map(_.toSet)
          _          <- journalLinks(links, open)
          _ <- spec.offers.traverse_(item =>
                 Either.cond(
                   !journals.contains(item.actor.text),
                   (),
                   failure(item.actor, "Post through the journal API.")
                 )
               )
          offers  <- spec.offers.traverse(offer)
          external = open ++ offers.map(_.port)
          _ <- Either.cond(
                 !links.exists((port, link) =>
                   participants.contains(port.actor) && external(link.target)
                 ),
                 (),
                 failure(spec.name, "An internally linked event cannot also arrive from outside.")
               )
        yield new Flow(
          name = spec.name,
          actors = participants,
          journals = journals,
          assertions = spec.assertions,
          links = links,
          banned = banned,
          capacities = capacities.sortBy(_.name),
          open = open,
          offers = offers.distinct,
          keys = ids.keysIterator.toVector
        )

final private[vow] class Flow private (
    val name: Name,
    val actors: Map[String, Flow.Actor],
    val journals: Map[String, Flow.Actor],
    val assertions: List[Source.Assertion],
    val links: Map[Flow.Port, Flow.Connection],
    val banned: List[List[Flow.StateRef]],
    val capacities: List[Flow.Capacity],
    val open: Set[Flow.Port],
    val offers: List[Flow.Message],
    val keys: Vector[String],
    val expanded: Boolean = false,
    val clock: Option[Timeline] = None
):
  import Flow.Port
  import Flow.State
  import Flow.Message
  import Flow.Step
  import Flow.Failure

  val orderedActors = actors.toList.sortBy((id, _) => id)
  val inlets        = open.toList.sortBy(port => (port.actor, port.shape.name))

  def closing(inputs: List[Message], labels: Vector[String], timeline: Option[Timeline]): Flow =
    new Flow(
      name,
      actors,
      journals,
      assertions,
      links,
      banned,
      capacities,
      Set.empty,
      (offers ++ inputs).distinct,
      labels,
      true,
      timeline
    )

  def inputScope: String =
    val domain = if open.nonEmpty then
      "Only the supplied examples were checked. Run again with --all-inputs to cover every allowed input."
    else if expanded then "Covered every allowed input using representative values."
    else "Checked all listed inputs."
    if journals.isEmpty then domain
    else domain + " The check starts after the application accepts journal entries."

  def scope: String =
    val domain = if open.nonEmpty then "SAMPLES ONLY | accept permits additional payloads"
    else if expanded then "all typed inputs"
    else "closed inputs"
    if journals.isEmpty then domain else domain + " | downstream of journal posts"

  def read(
      event: Source.Injection,
      labels: Vector[String]
  ): Either[List[Problem], Flow.Input] =
    val who = event.actor.text
    actors.get(who).toRight(List(event.actor.error("V401", s"Unknown participant '$who'."))).flatMap:
      participant =>
        val schema = participant.plan.schema
        val reader = new Scenario.Reader(schema, mutable.LinkedHashMap.from(labels.zipWithIndex))
        reader.record(event.event, schema.inputs, "source event").orDiagnostics
          .flatMap: value =>
            val message = Message(who, value)
            Either.cond(
              open(message.port) || offers.contains(message),
              Flow.Input(message, reader.labels),
              List(event.actor.error(
                "V402",
                s"External input $who.${value.shape.name} is outside this flow's offers."
              ))
            )

  def render(m: Message, labels: Vector[String]): String =
    m.actor + "." + m.data.render(actors(m.actor).plan.schema, labels)

  def describe(state: State, labels: Vector[String]): String =
    orderedActors.map((id, _) =>
      state.get(id).fold(id + ".start")(s => render(Message(id, s), labels))
    ).mkString(", ")

  private[vow] lazy val publicInputs: List[Port] =
    (open ++ offers.map(_.port)).toList.sortBy(port => (port.actor, port.shape.name))

  private[vow] lazy val publicRequests: List[Port] =
    orderedActors.flatMap: (id, actor) =>
      actor.plan.schema.requests.map(Port(id, _)).filterNot(links.contains)

  private[vow] def contracts: Set[String] =
    def publicPort(port: Port, role: String): String =
      val id    = port.actor
      val shape = port.shape
      val plan  = actors(id).plan
      val fields = shape.fields.map: f =>
        val owner = if f.kind.contains('.') then f.kind else plan.module.text + "." + f.kind
        f.name + ":" + owner + "=" + plan.schema.domains(f.kind).describe
      val source = shape.owner.getOrElse(plan.module.text)
      s"$role $id ${shape.name} $source " + fields.mkString(",")
    val inputs  = publicInputs.map(publicPort(_, "input")).toSet
    val outputs = publicRequests.map(publicPort(_, "request"))
    val protectedActors = actors.collect:
      case (id, actor) if actor.plan.commitments.nonEmpty =>
        "protected " + id + " " + actor.fingerprint
    val origins = links.collect:
      case (Port(id, request), link) if journals.contains(id) =>
        s"journal $id ${journals(id).fingerprint} ${request.name} -> ${link.target.actor} ${link.target.shape.name}"
    inputs ++ outputs ++ protectedActors ++ origins ++ assertions.map(_.text)

  def exceeded(states: Iterable[State]): Option[Flow.Capacity] =
    capacities.find(c => states.iterator.map(s => c.usage(s).toLong).sum > c.size.toLong)

  private[vow] def evidence(
      state: State,
      labels: Vector[String],
      resources: Boolean = true
  ): List[String] =
    val usage = capacities.filter(_ => resources).map(c => s"capacity ${c.name}=${c.usage(state)}")
    usage ++ orderedActors.flatMap: (id, actor) =>
      if actor.plan.commitments.isEmpty then None
      else state.get(id).map(saved => render(Message(id, saved), labels))

  def finished(state: State): Boolean =
    actors.forall((id, actor) => state.get(id).exists(s => actor.finish(s.shape.name)))

  def step(state: State, input: Message, limit: Int): Either[Failure, Step] =
    @tailrec
    def advance(
        current: State,
        todo: Queue[Message],
        emitted: List[Message],
        count: Int
    ): Either[Failure, Step] =
      todo.dequeueOption match
        case None =>
          val violation =
            banned.find(_.forall(_.active(current)))
          violation match
            case Some(terms) => Left(Failure(
                "V404",
                "Forbidden state " + terms.map(_.label).mkString(" and "),
                count
              ))
            case None =>
              exceeded(List(current)) match
                case Some(c) => Left(Failure(
                    "V404",
                    s"A single case exceeds ${c.name} capacity ${c.size}.",
                    count
                  ))
                case None => Right(Step(current, emitted.reverse, count))
        case Some(_) if count >= limit =>
          Left(Failure(
            "V403",
            "Delivery budget exhausted. Check for a link cycle or raise --budget.",
            count
          ))
        case Some((Message(id, event), rest)) =>
          val actor = actors(id)
          val saved = current.get(id)
          val result = if saved.exists(r => actor.finish(r.shape.name)) then
            Outcome.Reject("Finished")
          else Cell(saved, event).decide(actor.plan)
          result match
            case Outcome.Reject(why) =>
              Left(Failure(
                if count == 0 then "REJECT" else "V405",
                s"$id.${event.shape.name} rejected: $why",
                count + 1
              ))
            case Outcome.Commit(next, requests) =>
              val (linked, external) = requests.partitionMap: request =>
                links.get(Port(id, request.shape)) match
                  case None       => Right(Message(id, request))
                  case Some(link) => Left(link.deliver(request))
              advance(
                current.updated(id, next),
                rest.enqueueAll(linked),
                external.reverse ::: emitted,
                count + 1
              )
    advance(state, Queue(input), Nil, 0)
