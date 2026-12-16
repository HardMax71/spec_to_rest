package vow

import vow.FlowNames.Variants
import vow.FlowNames.call
import vow.FlowNames.construct
import vow.FlowNames.indent
import vow.FlowNames.list
import vow.ScalaTarget.Module
import vow.ScalaTarget.Renderer
import vow.ScalaTarget.fieldName

final private[vow] class ScalaFlow(flow: Flow, digest: String):
  private val api   = new FlowNames(flow)
  private val rules = new FlowRules(api)
  private val name  = flow.name.text + "Flow"

  def emit(testsOnly: Boolean, budget: Int): List[Module] =
    val checks = new FlowChecks(api, name, digest).emit(budget)
    if testsOnly then List(checks)
    else List(Module(name + ".scala", "package vow.generated.flows\n\n" + definition(name)), checks)

  private def variants(group: Variants, visibility: String = ""): String =
    if group.ports.isEmpty then s"  sealed trait ${group.group} derives CanEqual"
    else
      val cases = group.ports.map: port =>
        val id     = port.actor
        val shape  = port.shape
        val fields = shape.fields.map(f => s"${fieldName(f)}: ${api.names(id).typeName(f.kind)}")
        indent("case " + construct(group.tag(id, shape), fields), 4)
      s"  ${visibility}enum ${group.group} derives CanEqual:\n" + cases.mkString("\n")

  private def state: String =
    val fields = api.actors.map: (id, _) =>
      s"      ${api.fields(id)}: Option[${id}State] = None"
    "  final case class State(\n" + fields.mkString(",\n") + "\n  ) derives CanEqual"

  private def pending: String =
    val projections = api.actors.collect:
      case (id, actor) if actor.plan.projections.nonEmpty =>
        val cases = actor.plan.schema.states.map: shape =>
          val open = actor.plan.projections.flatMap: duty =>
            duty.pending.get(shape).map: indices =>
              val fields = indices.map(i => s"saved.${fieldName(shape.fields(i))}")
              api.duties(id, duty.terms, fields)
          val variant = api.states(id).variant(id, shape)
          val read = if shape.fields.isEmpty then variant
          else if open.isEmpty then "_: " + variant else "saved: " + variant
          read -> list(open)
        val field = api.fields(id)
        s"    val ${field}Duties = state.$field.toList.flatMap:\n" + indent(
          FlowNames.cases(cases),
          6
        )
    val names = api.actors.collect {
      case (id, actor) if actor.plan.projections.nonEmpty => api.fields(id) + "Duties"
    }
    val result = if names.isEmpty then "Nil" else names.mkString(" ++\n      ")
    (("  def pending(state: State): List[Commitment] =" :: projections) :+ ("    " + result))
      .mkString("\n")

  private def publisher(id: String, actor: Flow.Actor): String =
    val plan    = actor.plan
    val owner   = api.journalNames(id)
    val journal = s"$owner.Journal"
    val body = new Renderer(plan, owner, api.types(id), api.journalTag(id, _)).body.dropWhile(
      _.isEmpty
    ).mkString("\n")
    val routes = plan.schema.requests.map: request =>
      val args   = request.fields.map(field => "r." + fieldName(field))
      val prefix = if args.isEmpty then "" else "r: "
      val target = api.linked(id, request, args)
      s"        case $prefix$owner.Request.${api.journalTag(id, request)} =>\n" + indent(target, 10)
    s"""  object $owner:
       |${indent(body)}
       |
       |  def post$id(
       |      book: $journal.Book,
       |      previous: State,
       |      post: $journal.Input
       |  ): Either[String, ($journal.Book, Transition)] =
       |    def route(request: $owner.Request): Event =
       |      request match
       |${routes.mkString("\n")}
       |
       |    def applyAll(requests: List[$owner.Request]): Either[String, Transition] =
       |      val start = Transition(previous, usage(previous, previous), Nil)
       |      requests.foldLeft[Either[String, Transition]](Right(start)): (result, request) =>
       |        for
       |          prior <- result
       |          step <- decide(prior.next, route(request)).left.map(_.toString)
       |        yield Transition(step.next, usage(previous, step.next), prior.requests ++ step.requests)
       |
       |    for
       |      updated <- book.append(post)
       |      entry <- updated.entries.lastOption.toRight("Missing journal entry")
       |      transition <- applyAll(entry.requests)
       |    yield (updated, transition)""".stripMargin

  private def forbidden: String =
    val blocked = flow.banned.map: group =>
      group.map(ref => rules.matches(ref.actor, ref.state, "state")).mkString(
        "(",
        " &&\n      ",
        ")"
      )
    val cases = blocked.head :: blocked.tail.map(indent(_))
    "  private def forbidden(state: State): Boolean =\n    " + cases.mkString(" ||\n    ")

  private def usage: String =
    val counts = flow.capacities.map: c =>
      val holders = c.holders.toList.sortBy(ref => (ref.actor, ref.state)).map(ref =>
        s"(if ${rules.matches(ref.actor, ref.state, "state")} then 1 else 0)"
      )
      s"    def count${c.name}(state: State): Int =\n      " + holders.mkString(" +\n      ")
    val resources = flow.capacities.map: c =>
      val counter = "count" + c.name
      call(
        "Resource",
        List("\"" + c.name + "\"", c.size.toString, counter + "(before)", counter + "(after)")
      )
    (("  def usage(before: State, after: State): List[Resource] =" :: counts) :+ indent(
      list(resources),
      4
    ))
      .mkString("\n")

  private def complete: String =
    val checks = Option.when(flow.banned.nonEmpty)(
      """if forbidden(state) then Left(Failure.InvalidState("Forbidden state"))"""
    ).toList ++ Option.when(flow.capacities.nonEmpty)(
      """if resources.exists(r => r.after > r.limit) then
        |      Left(Failure.InvalidState("Capacity exceeded"))""".stripMargin
    )
    val finish = (checks :+ "Right(Transition(state, resources, requests))").mkString("\n    else ")
    s"""  private def complete(
       |      previous: State,
       |      state: State,
       |      requests: List[Request]
       |  ): Either[Failure, Transition] =
       |    val resources = usage(previous, state)
       |    $finish""".stripMargin

  private def results: String =
    """  final case class Transition(
      |      next: State,
      |      resources: List[Resource],
      |      requests: List[Request]
      |  ) derives CanEqual:
      |    def commitments: List[Commitment] =
      |      pending(next)
      |
      |    def reserve(totals: Map[String, Int]): Option[Map[String, Int]] =
      |      resources.foldLeft(Option(totals)): (prior, resource) =>
      |        for
      |          counts    <- prior
      |          used      <- counts.get(resource.name)
      |          nextCount <- resource.reserve(used)
      |        yield counts.updated(resource.name, nextCount)
      |
      |  enum Failure(val code: String) derives CanEqual:
      |    case Rejected(reason: String)        extends Failure("REJECT")
      |    case OutsideFlow                     extends Failure("V402")
      |    case BudgetExhausted                 extends Failure("V403")
      |    case InvalidState(reason: String)    extends Failure("V404")
      |    case LinkedRejection(reason: String) extends Failure("V405")""".stripMargin

  private def resource: String =
    """  final case class Resource(name: String, limit: Int, before: Int, after: Int) derives CanEqual:
      |    def reserve(used: Int): Option[Int] =
      |      val others = used.toLong - before
      |      val valid  = before >= 0 && after >= 0 && others >= 0 && used <= limit
      |      Option.when(valid && others + after <= limit)((others + after).toInt)""".stripMargin

  def definition(objectName: String): String =
    val linked = api.links.ports.nonEmpty
    val header = s"""object $objectName:
                    |  val model: String = "$digest"""".stripMargin
    val domains = ScalaTarget.domains(api.domains).dropWhile(_.isEmpty).mkString("\n")
    val states =
      api.actors.map((id, actor) => variants(api.states(id)) + rules.predicates(id, actor))
    val finished = "  def finished(state: State): Boolean =\n    " +
      api.actors.map(rules.finished).mkString(" &&\n      ")
    val sections =
      List(header) ++ Option.when(linked)("  import scala.collection.immutable.Queue") ++
        Option.when(domains.nonEmpty)(domains) ++ List(
          variants(api.events),
          variants(api.requests),
          variants(api.duties)
        ) ++ states ++ List(state, results, rules.decide, rules.allows, pending, finished) ++
        Option.when(linked)(variants(api.links, "private ")) ++ rules.implementation ++
        Option.when(flow.banned.nonEmpty)(forbidden) ++ List(complete, resource, usage) ++ api
          .journals.map(publisher)
    sections.mkString("", "\n\n", "\n")
