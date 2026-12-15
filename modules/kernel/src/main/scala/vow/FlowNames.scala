package vow

import vow.ScalaTarget.Names

private[vow] object FlowNames:
  type Port = (String, Shape)

  def indent(text: String, spaces: Int = 2): String =
    val prefix = " " * spaces
    text.linesIterator.map(line => if line.isEmpty then "" else prefix + line).mkString("\n")

  def call(name: String, args: Iterable[String], width: Int = 76): String =
    val compact = args.mkString(name + "(", ", ", ")")
    if compact.length <= width && !compact.contains('\n') then compact
    else name + "(\n" + indent(args.mkString(",\n")) + "\n)"

  def construct(name: String, args: Iterable[String]): String =
    if args.isEmpty then name else call(name, args)

  def cases(rows: List[(String, String)]): String =
    val width = rows.map(_._1.length).maxOption.getOrElse(0)
    rows.map: (pattern, answer) =>
      val line = "case " + pattern.padTo(width, ' ') + " => " + answer
      if line.length <= 92 && !answer.contains('\n') then line
      else "case " + pattern + " =>\n" + indent(answer)
    .mkString("\n")

  def list(args: Iterable[String]): String =
    if args.isEmpty then "Nil" else call("List", args)

  private def distinct[A](
      choices: List[(A, String, String)],
      reserved: Set[String]
  ): Map[A, String] =
    val counts = choices.groupMapReduce(_._2)(_ => 1)(_ + _)
    val preferred = choices.map: (key, simple, qualified) =>
      val name = if counts(simple) == 1 && !reserved(simple) then simple else qualified
      key -> name
    val used = scala.collection.mutable.Set.from(reserved)
    preferred.map: (key, name) =>
      val free = Iterator.single(name) ++ Iterator.from(2).map(i => s"${name}_$i")
      key -> free.find(used.add).getOrElse(name)
    .toMap

  final class Variants(val group: String, val ports: List[Port]):
    lazy val shapes: Map[String, Shape] = ports.map((_, shape) => shape.name -> shape).toMap

    private val names = distinct(
      ports.map { (id, shape) =>
        val short = shape.name.replace(".", "")
        ((id, shape.name), short, id + short)
      },
      Set(group, "CanEqual", "String", "Int", "Boolean")
    )

    def tag(id: String, shape: Shape): String =
      names(id -> shape.name)

    def predicate(id: String, shape: Shape): String =
      val label = tag(id, shape)
      val name  = "is" + label
      if ports.exists(_._2.fields.exists(_.name == name)) then "is_" + label else name

    def variant(id: String, shape: Shape): String =
      group + "." + tag(id, shape)

    def apply(id: String, shape: Shape, fields: Iterable[String]): String =
      construct(variant(id, shape), fields)

final private[vow] class FlowNames(val flow: Flow):
  import FlowNames.Variants

  val actors   = flow.actors.toList.sortBy(_._1)
  val journals = flow.journals.toList.sortBy(_._1)
  val journalPorts = journals.map: (id, actor) =>
    val schema = actor.plan.schema
    id -> new Variants("Journal", (schema.inputs ++ schema.requests).map(id -> _))
  .toMap

  def journalTag(id: String, shape: Shape): String =
    if shape.name.contains('.') then journalPorts(id).tag(id, shape) else shape.name

  val events   = new Variants("Event", flow.publicInputs)
  val requests = new Variants("Request", flow.publicRequests)
  val links = new Variants(
    "Link",
    flow.links.toList.collect {
      case ((id, _), target) if flow.actors.contains(id) => target
    }.distinct.sortBy((id, shape) => (id, shape.name))
  )
  val duties = new Variants(
    "Commitment",
    actors.flatMap((id, actor) =>
      actor.plan.projections.map(p => id -> p.terms)
    ).distinct
  )

  val states = actors.map: (id, actor) =>
    id -> new Variants(id + "State", actor.plan.schema.states.map(id -> _))
  .toMap

  val fields = FlowNames.distinct(
    actors.map((id, _) =>
      (id, ScalaTarget.memberName(id), "participant" + id)
    ),
    Set.empty
  )

  private val reserved = ScalaTarget.commonTypes ++ ScalaTarget.journalTypes ++
    Set(
      "Link",
      "Commitment",
      "Failure",
      "Transition",
      "Resource",
      "Step",
      "Queue",
      "Unit",
      "Previous",
      flow.name.text + "Flow"
    ) ++ actors.flatMap((id, _) => List(id + "State", id + "Input"))

  val journalNames = FlowNames.distinct(journals.map((id, _) => (id, id, id + "Source")), reserved)

  final private case class Declaration(origin: String, kind: String, domain: Domain)
  final private case class Use(actor: String, declaration: Declaration, local: String)

  // A local declaration belongs to one participant. Only a pinned import can cross a link.
  private val declarations = (actors ++ journals).flatMap: (id, actor) =>
    val plan   = actor.plan
    val schema = plan.schema
    val used =
      (schema.states ++ schema.inputs ++ schema.requests).flatMap(_.fields.map(_.kind)).toSet
    schema.domains.toList.sortBy(_._1).collect:
      case (kind, domain) if used(kind) || plan.journal.isDefined =>
        val origin = plan.pinFor(kind).fold(id)(_.render)
        val local  = schema.aliases.getOrElse(kind, kind.split('.').last)
        Use(id, Declaration(origin, kind, domain), local)

  private val unique = declarations.distinctBy(_.declaration)
  private val caseNames =
    (states.values.toList ++ journalPorts.values ++ List(events, requests, links, duties)).flatMap:
      group =>
        group.ports.map(group.tag)
  private val assigned = FlowNames.distinct(
    unique.map(use => (use.declaration, use.local, use.actor + use.local)),
    reserved ++ journalNames.values ++ caseNames
  )
  val domains = unique.map(_.declaration).map(d => assigned(d) -> d.domain).sortBy(_._1)
  val types = declarations.groupMap(_.actor)(use =>
    use.declaration.kind -> assigned(use.declaration)
  ).view.mapValues(_.toMap).toMap.withDefaultValue(Map.empty)
  val names = (actors ++ journals).map((id, a) => id -> new Names(a.plan, id, types(id))).toMap

  def incoming(id: String): List[(Variants, Shape)] =
    List(events, links).flatMap(group =>
      group.ports.collect {
        case (owner, shape) if owner == id => group -> shape
      }
    )

  def linked(id: String, request: Shape, args: Vector[String]): String =
    val (target, input) = flow.links(id -> request)
    val fields          = request.fields.zip(args).toMap
    val group           = if flow.journals.contains(id) then events else links
    group(target, input, input.fields.map(fields))
