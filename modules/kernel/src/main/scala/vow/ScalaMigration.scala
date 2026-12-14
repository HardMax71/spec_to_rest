package vow

private[vow] object ScalaMigration:
  def moduleName(mapping: Migration): String =
    s"${mapping.old.process}MigrationV${mapping.old.version}ToV${mapping.next.version}"

  def emit(mapping: Migration): ScalaTarget.Module =
    val old      = mapping.old
    val next     = mapping.next
    val name     = moduleName(mapping)
    val target   = next.process + "Decision"
    val names    = new ScalaTarget.Names(next.schema, target)
    val key      = old.schema.key
    val priorKey = new ScalaTarget.Names(old.schema, "Previous").typeName(key)
    val pkg      = "vow.generated." + next.module.text
    val declarations = ScalaTarget.declarations(old, "Previous").map(line =>
      if line.isEmpty then line else "  " + line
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
    ) ++ method("state", "State", old.schema.states, mapping.states, names) ++
      method("event", "Event", old.schema.inputs, mapping.inputs, names) ++
      method("request", "Request", old.schema.requests, mapping.requests, names)
    ScalaTarget.Module(name + ".scala", lines.mkString("", "\n", "\n"))

  private def method(
      name: String,
      group: String,
      sources: List[Shape],
      table: Map[Shape, Construct],
      names: ScalaTarget.Names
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
        val branch  = s"      case $pattern =>"
        if dest.args.isEmpty then List(branch, s"        Some($current)")
        else
          val bindings =
            dest.shape.fields.zip(dest.args).zipWithIndex.map { case ((field, arg), i) =>
              val raw = arg match
                case Atom.Slot(index) => s"saved.${ScalaTarget.fieldName(source.fields(index))}"
                case Atom.Number(n)   => n.toString
              s"          v$i <- Current.${names.typeName(field.kind)}($raw)"
            }
          val args = dest.args.indices.map(i => s"v$i").mkString(", ")
          List(branch, "        for") ++ bindings :+ s"        yield $current($args)"
