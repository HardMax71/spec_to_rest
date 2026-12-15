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
    val choices = old.schema.domains.collect:
      case (kind, Domain.Choice(members)) if used(kind) => kind -> members
    val series = old.schema.domains.collect:
      case (kind, Domain.Series(members, _, _)) if used(kind) => kind -> members
    val items = series.toList.sortBy(_._1).flatMap: (kind, members) =>
      val from       = "Previous." + previous.itemName(kind)
      val to         = "Current." + names.itemName(kind)
      val targetType = names.typeName(kind)
      List(
        "",
        s"  private def convert_$targetType(value: Previous.${previous.typeName(kind)}): Option[Current.$targetType] =",
        s"    def item(entry: $from): $to =",
        "      entry match"
      ) ++
        members.map(m => s"        case $from.$m => $to.$m") ++
        List(s"    Current.$targetType(value.map(item))")
    val conversions = choices.toList.sortBy(_._1).flatMap: (kind, members) =>
      val from = s"Previous.${previous.typeName(kind)}"
      val to   = s"Current.${names.typeName(kind)}"
      List(
        "",
        s"  private def convert_${names.typeName(kind)}(value: $from): Option[$to] =",
        "    value match"
      ) ++ members.map(member => s"      case $from.$member => Some($to.$member)")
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
    ) ++ conversions ++ items ++ method(
      "state",
      "State",
      old.schema.states,
      mapping.states,
      names,
      choices.keySet ++ series.keySet,
      previous
    ) ++
      method(
        "event",
        "Event",
        old.schema.inputs,
        mapping.inputs,
        names,
        choices.keySet ++ series.keySet,
        previous
      ) ++
      method(
        "request",
        "Request",
        old.schema.requests,
        mapping.requests,
        names,
        choices.keySet ++ series.keySet,
        previous
      ) ++
      old.journal.toList.flatMap(ScalaJournal.migration(_, names, old.schema.requests.nonEmpty))
    ScalaTarget.Module(name + ".scala", lines.mkString("", "\n", "\n"))

  private def method(
      name: String,
      group: String,
      sources: List[Shape],
      table: Map[Shape, Construct],
      names: ScalaTarget.Names,
      choices: Set[String],
      previous: ScalaTarget.Names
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
              val kind  = names.typeName(field.kind)
              val slots = source.fields.map(f => "saved." + ScalaTarget.fieldName(f))
              def translate(value: Atom): String = value match
                case Atom.Slot(index) =>
                  val raw = s"saved.${ScalaTarget.fieldName(source.fields(index))}"
                  if choices(field.kind) then s"convert_$kind($raw)" else s"Current.$kind($raw)"
                case Atom.Number(n)         => s"Current.$kind($n)"
                case Atom.Member(_, member) => s"Option(Current.$kind.$member)"
                case Atom.Select(test, yes, no) =>
                  s"(if ${previous.condition(test, slots, "Previous.")} then ${translate(yes)} else ${translate(no)})"
                case _ => s"Current.$kind(${names.expression(value, slots, "Current.")})"
              s"          v$i <- ${translate(arg)}"
            }
          val args = dest.args.indices.map(i => s"v$i").mkString(", ")
          List(branch, "        for") ++ bindings :+ s"        yield $current($args)"
