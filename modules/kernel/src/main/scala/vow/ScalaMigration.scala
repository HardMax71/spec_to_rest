package vow

private[vow] object ScalaMigration:
  def moduleName(mapping: Migration): String =
    s"${mapping.old.process}MigrationV${mapping.old.version}ToV${mapping.next.version}"

  def emit(mapping: Migration): ScalaTarget.Module =
    val old      = mapping.old
    val next     = mapping.next
    val name     = moduleName(mapping)
    val target   = next.process + "Decision"
    val names    = new ScalaTarget.Names(next, target)
    val key      = old.schema.key
    val previous = new ScalaTarget.Names(old, "Previous")
    val priorKey = previous.typeName(key)
    val used = (old.schema.states ++ old.schema.inputs ++ old.schema.requests)
      .flatMap(_.fields.map(_.kind)).toSet
    val fields = new Fields(previous, names, next.schema)
    val choices = old.schema.orderedDomains.flatMap: (kind, domain) =>
      if used(kind) then fields.mapping(kind, domain) else None
    val pkg = "vow.generated." + next.module.text
    val declarations = ScalaTarget.declarations(old, "Previous").map(line =>
      if line.isEmpty then line else "  " + line.replace("\n", "\n  ")
    )
    val lines = List(
      s"package $pkg",
      "",
      s"object $name:",
      s"  import _root_.$pkg.$target as Current",
      "",
      s"  val fromVersion: Int = ${old.version}",
      s"  val toVersion: Int = ${next.version}",
      s"  val fromHash: String = \"${old.digest}\"",
      s"  val toHash: String = \"${next.digest}\"",
      s"  val mappingHash: String = \"${mapping.digest}\"",
      "",
      "  object Previous:"
    ) ++ declarations ++ List(
      "",
      "  private def compatible: Boolean =",
      """    Current.version == toVersion && Current.sourceHash == toHash && Current.verification == "CHECKED"""",
      "",
      s"  def key(value: Previous.$priorKey): Option[Current.${names.typeName(key)}] =",
      s"    if compatible then Current.${names.typeName(key)}(value) else None"
    ) ++ choices.flatMap(definition => List("", definition)) ++
      method("state", "State", old.schema.states, mapping.states, fields) ++
      method("event", "Event", old.schema.inputs, mapping.inputs, fields) ++
      method("request", "Request", old.schema.requests, mapping.requests, fields) ++
      old.journal.toList.flatMap(ScalaJournal.migration(_, names, old.schema.requests.nonEmpty))
    ScalaTarget.Module(name + ".scala", lines.mkString("", "\n", "\n"))

  enum Argument:
    case Value(expression: String)
    case Checked(name: String, validation: String)

  def construct(target: String, fields: Vector[Argument]): String =
    val checks = fields.collect:
      case Argument.Checked(name, check) => s"  $name <- $check"
    val arguments = fields.map:
      case Argument.Value(expression) => expression
      case Argument.Checked(name, _)  => name
    val result = FlowNames.construct(target, arguments)
    if checks.isEmpty then s"Some($result)"
    else "for\n" + checks.mkString("\n") + s"\nyield $result"

  final class Fields(previous: ScalaTarget.Names, current: ScalaTarget.Names, schema: Schema):
    def mapping(kind: String, domain: Domain): Option[String] =
      def choices(from: String, to: String, members: Vector[String]): String =
        val cases =
          members.map(member => s"      case Previous.$from.$member => Current.$to.$member")
        s"  private def migrate$to(value: Previous.$from): Current.$to =\n    value match\n" +
          cases.mkString("\n")
      domain match
        case Domain.Choice(members) =>
          Some(choices(previous.typeName(kind), current.typeName(kind), members))
        case Domain.Series(members, _, _) =>
          Some(choices(previous.itemName(kind), current.itemName(kind), members))
        case _ => None

    private def copied(field: Field, source: String): String =
      schema.domains(field.kind) match
        case Domain.Choice(_)       => s"migrate${current.typeName(field.kind)}($source)"
        case Domain.Series(_, _, _) => s"$source.map(migrate${current.itemName(field.kind)})"
        case _                      => source

    private def argument(field: Field, value: String): Argument =
      schema.domains(field.kind) match
        case Domain.Choice(_) => Argument.Value(value)
        case _ =>
          val name = "next" + field.name.capitalize
          Argument.Checked(name, s"Current.${current.typeName(field.kind)}($value)")

    def copyField(field: Field): Argument =
      argument(field, copied(field, "saved." + ScalaTarget.fieldName(field)))

    def project(source: Shape, target: Construct): Vector[Argument] =
      val slots = source.fields.map(field => "saved." + ScalaTarget.fieldName(field))
      target.shape.fields.zip(target.args).map: (field, expression) =>
        def render(value: Atom): String = value match
          case Atom.Slot(index) => copied(field, slots(index))
          case Atom.Select(test, yes, no) =>
            val condition = previous.condition(test, slots, "Previous.")
            s"if $condition then ${render(yes)} else ${render(no)}"
          case _ => current.expression(value, slots, "Current.")
        argument(field, render(expression))

  private def method(
      name: String,
      group: String,
      sources: List[Shape],
      table: Map[Shape, Construct],
      fields: Fields
  ): List[String] =
    if sources.isEmpty then Nil
    else
      List(
        "",
        s"  def $name(value: Previous.$group): Option[Current.$group] =",
        "    if !compatible then None",
        "    else value match"
      ) ++ sources.flatMap: source =>
        val dest    = table(source)
        val old     = s"Previous.$group.${ScalaTarget.tag(source)}"
        val current = s"Current.$group.${ScalaTarget.tag(dest.shape)}"
        val pattern = if source.fields.isEmpty then old else s"saved: $old"
        val result  = construct(current, fields.project(source, dest))
        List(s"      case $pattern =>", FlowNames.indent(result, 8))
