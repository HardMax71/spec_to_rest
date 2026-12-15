package vow

import cats.syntax.all.*

import scala.annotation.tailrec
import scala.collection.immutable.Queue
import scala.collection.mutable

private[vow] object Flow:
  type State = Map[String, Record]
  final case class Message(actor: String, data: Record) derives CanEqual
  final case class Capacity(name: String, size: Int, holders: Set[(String, String)]):
    def usage(state: State): Int =
      state.count((id, record) => holders(id -> record.shape.name))

  final case class Actor(plan: Plan, finish: Set[String], fingerprint: String)
  final case class Step(state: State, outgoing: List[Message], cost: Int)
  final case class Failure(code: String, detail: String, cost: Int)

  def link(
      spec: Source.Network,
      modules: Map[String, Verify.Checked],
      fingerprints: Map[String, String]
  ): Either[List[Problem], Flow] =
    def failure(at: Name, text: String): List[Problem] =
      List(at.error("V401", text))
    def actor(n: Name): Either[List[Problem], Plan] =
      modules.get(n.text).map(_.plan).toRight(failure(n, s"Unknown participant '${n.text}'."))
    def channel(n: Name, port: Name, outputs: Boolean): Either[List[Problem], Shape] =
      actor(n).flatMap: plan =>
        val options = if outputs then plan.schema.requests
        else if plan.journal.isDefined then Nil else plan.schema.inputs
        options.find(_.name == port.text).toRight(failure(
          port,
          s"Unknown ${if outputs then "sink" else "source"} ${n.text}.${port.text}."
        ))
    def known(id: Name, state: Name): Either[List[Problem], Unit] =
      actor(id).flatMap: plan =>
        Either.cond(
          plan.journal.isEmpty && plan.schema.states.exists(_.name == state.text),
          (),
          failure(state, s"Unknown state ${id.text}.${state.text}.")
        )
    def unique(names: List[Name]): Either[List[Problem], Unit] =
      Resolve.unique(names).toEither.leftMap(_.toChain.toList)
    def split(term: Name): (Name, Name) =
      val parts = term.text.split('.')
      term.copy(text = parts.head) -> term.copy(text = parts.last)
    val ids = mutable.LinkedHashMap.empty[String, Int]
    for
      _ <- Either.cond(
             spec.edition.text == "1",
             (),
             failure(spec.edition, "Use edition 1 for a flow.")
           )
      _ <- unique(spec.actors.map(_.actor))
      actors <- spec.actors.traverse: p =>
                  for
                    plan <- actor(p.actor)
                    _    <- unique(p.finish)
                    _ <- Either.cond(
                           modules(p.actor.text).proved,
                           (),
                           modules(p.actor.text).unresolved
                         )
                    _ <- Either.cond(
                           plan.journal.isDefined == p.finish.isEmpty,
                           (),
                           failure(
                             p.actor,
                             if plan.journal.isDefined then
                               "Use 'journal' instead of 'finish' for a journal source."
                             else
                               "Expected a receipt journal. Use 'finish' for an ordinary participant."
                           )
                         )
                    _ <- p.finish.traverse_(known(p.actor, _))
                    _ <- Either.cond(
                           !plan.projections.exists(d =>
                             d.pending.keys.exists(s => p.finish.exists(_.text == s.name))
                           ),
                           (),
                           failure(p.actor, "A finish state still has a pending commitment.")
                         )
                  yield p.actor.text -> Actor(
                    plan,
                    p.finish.map(_.text).toSet,
                    fingerprints(p.file.text)
                  )
      (sources, participants) = actors.partition(_._2.plan.journal.isDefined)
      journalIds              = sources.map(_._1).toSet
      _ <- Either.cond(
             participants.nonEmpty,
             (),
             failure(spec.name, "A journal needs a downstream participant.")
           )
      _ <- unique(spec.links.map(l => l.output.copy(text = l.sender.text + "." + l.output.text)))
      links <- spec.links.traverse: l =>
                 for
                   output <- channel(l.sender, l.output, true)
                   input  <- channel(l.receiver, l.input, false)
                   from   <- actor(l.sender)
                   to     <- actor(l.receiver)
                   _ <- Either.cond(
                          output.fields.size == input.fields.size && output.fields.forall: f =>
                            input.fields.contains(f) && from.schema.domains(f.kind) == to.schema
                              .domains(f.kind) &&
                              (l.sender.text == l.receiver.text ||
                                from.pinFor(f.kind).exists(p => to.dependencies.contains(p))),
                          (),
                          failure(
                            l.input,
                            "Link fields must have matching names and types. Import shared types from the same pinned library."
                          )
                        )
                 yield (l.sender.text, output) -> (l.receiver.text, input)
      banned <- spec.forbidden.traverse: terms =>
                  val pairs = terms.map(split)
                  unique(pairs.map(_._1)) *> pairs.traverse((who, state) =>
                    known(who, state).as(who.text -> state.text)
                  )
      _ <- unique(spec.capacities.map(_.name))
      capacities <- spec.capacities.traverse: c =>
                      for
                        size <- c.size.text.toIntOption.filter(_ > 0).toRight(failure(
                                  c.size,
                                  "Capacity must be a positive 32-bit integer."
                                ))
                        _ <- unique(c.holders)
                        holders <- c.holders.traverse: term =>
                                     val (who, state) = split(term)
                                     known(who, state) *> Either.cond(
                                       !actors.exists((id, a) =>
                                         id == who.text && a.finish(state.text)
                                       ),
                                       who.text -> state.text,
                                       failure(term, "A final state cannot keep a shared resource.")
                                     )
                      yield Capacity(c.name.text, size, holders.toSet)
      open <- spec.inlets.traverse: (who, port) =>
                channel(who, port, false).map(who.text -> _)
      _ <- spec.actors.filter(p => journalIds(p.actor.text)).traverse_ { p =>
             val requests = modules(p.actor.text).plan.schema.requests
             Either.cond(
               requests.nonEmpty && requests.forall(r =>
                 links.toMap.get(p.actor.text -> r).exists(open.contains)
               ),
               (),
               failure(p.actor, "Link every journal request to an accepted downstream event.")
             )
           }
      _ <- spec.offers.traverse_(item =>
             Either.cond(
               !journalIds(item.actor.text),
               (),
               failure(item.actor, "Post through the journal API.")
             )
           )
      offers <- spec.offers.traverse: item =>
                  actor(item.actor).flatMap: plan =>
                    val reader = new Scenario.Reader(plan.schema, ids)
                    reader.record(item.event, plan.schema.inputs, "source event").toEither.leftMap(
                      _.toChain.toList
                    )
                      .map(Message(item.actor.text, _))
      _ <- Either.cond(
             !links.filterNot(l => journalIds(l._1._1)).exists(l =>
               open.contains(l._2) || offers.exists(x => (x.actor, x.data.shape) == l._2)
             ),
             (),
             failure(spec.name, "An internally linked event cannot also arrive from outside.")
           )
    yield new Flow(
      spec.name,
      participants.toMap,
      sources.toMap,
      spec.assertions,
      links.toMap,
      banned,
      capacities.sortBy(_.name),
      open.toSet,
      offers.distinct,
      ids.keys.toVector
    )

final private[vow] class Flow private (
    val name: Name,
    val actors: Map[String, Flow.Actor],
    val journals: Map[String, Flow.Actor],
    val assertions: List[Source.Assertion],
    val links: Map[(String, Shape), (String, Shape)],
    val banned: List[List[(String, String)]],
    val capacities: List[Flow.Capacity],
    val open: Set[(String, Shape)],
    val offers: List[Flow.Message],
    val keys: Vector[String],
    val expanded: Boolean = false,
    val clock: Option[Timeline] = None
):
  import Flow.State
  import Flow.Message
  import Flow.Step
  import Flow.Failure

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
  ): Either[List[Problem], (Message, Vector[String])] =
    val who = event.actor.text
    actors.get(who).toRight(List(event.actor.error("V401", s"Unknown participant '$who'."))).flatMap:
      participant =>
        val schema = participant.plan.schema
        val reader = new Scenario.Reader(schema, mutable.LinkedHashMap.from(labels.zipWithIndex))
        reader.record(event.event, schema.inputs, "source event").toEither.leftMap(_.toChain.toList)
          .flatMap: value =>
            val message = Message(who, value)
            Either.cond(
              open(who -> value.shape) || offers.contains(message),
              message -> reader.labels,
              List(event.actor.error(
                "V402",
                s"External input $who.${value.shape.name} is outside this flow's offers."
              ))
            )

  def render(m: Message, labels: Vector[String]): String =
    m.actor + "." + m.data.render(actors(m.actor).plan.schema, labels)

  def describe(state: State, labels: Vector[String]): String =
    actors.keys.toList.sorted.map(id =>
      state.get(id).fold(id + ".start")(s => render(Message(id, s), labels))
    ).mkString(", ")

  private[vow] lazy val publicInputs: List[(String, Shape)] =
    (open ++ offers.map(m => m.actor -> m.data.shape)).toList.sortBy((id, s) => (id, s.name))

  private[vow] lazy val publicRequests: List[(String, Shape)] =
    actors.toList.sortBy(_._1).flatMap: (id, actor) =>
      actor.plan.schema.requests.filterNot(s => links.contains(id -> s)).map(id -> _)

  private[vow] def contracts: Set[String] =
    def publicPort(id: String, shape: Shape, role: String): String =
      val plan = actors(id).plan
      val fields = shape.fields.map: f =>
        val owner = if f.kind.contains('.') then f.kind else plan.module.text + "." + f.kind
        f.name + ":" + owner + "=" + plan.schema.domains(f.kind).describe
      val source = shape.owner.getOrElse(plan.module.text)
      s"$role $id ${shape.name} $source " + fields.mkString(",")
    val inputs  = publicInputs.map((id, shape) => publicPort(id, shape, "input")).toSet
    val outputs = publicRequests.map((id, shape) => publicPort(id, shape, "request"))
    val protectedActors = actors.collect:
      case (id, actor) if actor.plan.commitments.nonEmpty =>
        "protected " + id + " " + actor.fingerprint
    val origins = links.collect:
      case ((id, request), (target, event)) if journals.contains(id) =>
        s"journal $id ${journals(id).fingerprint} ${request.name} -> $target ${event.name}"
    inputs ++ outputs ++ protectedActors ++ origins ++ assertions.map(_.text)

  def exceeded(states: Iterable[State]): Option[Flow.Capacity] =
    capacities.find(c => states.iterator.map(s => c.usage(s).toLong).sum > c.size.toLong)

  private[vow] def evidence(
      state: State,
      labels: Vector[String],
      resources: Boolean = true
  ): List[String] =
    val usage = capacities.filter(_ => resources).map(c => s"capacity ${c.name}=${c.usage(state)}")
    usage ++ actors.keys.toList.sorted.flatMap: id =>
      val plan = actors(id).plan
      Option.when(plan.commitments.nonEmpty)(state.get(id).map(s => render(Message(id, s), labels))).flatten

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
            banned.find(_.forall((id, s) => current.get(id).exists(_.shape.name == s)))
          violation match
            case Some(terms) => Left(Failure(
                "V404",
                "Forbidden state " + terms.map((id, s) => id + "." + s).mkString(" and "),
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
          val cell = new Cell(
            Route(saved.map(_.shape), event.shape),
            saved.toVector.flatMap(_.values) ++ event.values
          )
          val result = if saved.exists(r => actor.finish(r.shape.name)) then
            Outcome.Reject("Finished")
          else cell.decide(actor.plan)
          result match
            case Outcome.Reject(why) =>
              Left(Failure(
                if count == 0 then "REJECT" else "V405",
                s"$id.${event.shape.name} rejected: $why",
                count + 1
              ))
            case Outcome.Commit(next, requests) =>
              val routed = requests.foldLeft(rest -> emitted): (acc, request) =>
                links.get(id -> request.shape) match
                  case None => acc._1 -> (Message(id, request) :: acc._2)
                  case Some((target, shape)) =>
                    val data = Record(
                      shape,
                      shape.fields.map(f => request.values(request.shape.fields.indexOf(f)))
                    )
                    acc._1.enqueue(Message(target, data)) -> acc._2
              advance(current.updated(id, next), routed._1, routed._2, count + 1)
    advance(state, Queue(input), Nil, 0)
