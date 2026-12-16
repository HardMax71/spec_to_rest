package vow

import cats.data.Validated
import cats.syntax.all.*
import vow.Resolve.Checked
import vow.Resolve.orDiagnostics

object Modules:
  final case class Pin(module: String, version: Int, digest: String):
    def render: String =
      s"$module version $version $digest"

  final private[vow] case class Channel(
      name: Name,
      input: Boolean,
      shapes: List[Shape],
      locations: List[Name]
  ):
    def bind(local: Name): Channel =
      copy(name = local, locations = locations.map(_.copy(at = local.at)))

    def qualified: List[Shape] =
      shapes.map(s => s.copy(name = name.text + "." + s.name))

  final private[vow] case class Scope(
      names: Map[String, String],
      domains: Map[String, Domain],
      ports: List[Channel]
  ):
    def sources: Map[String, Name] =
      ports.filter(_.input).flatMap(p =>
        p.locations.map(n => (p.name.text + "." + n.text) -> n)
      ).toMap

    def schema(key: String, states: List[Shape]): Schema =
      val (source, sink) = ports.partition(_.input)
      val aliases        = names.collect { case (local, kind) if local != kind => kind -> local }
      Schema(key, domains, states, source.flatMap(_.qualified), sink.flatMap(_.qualified), aliases)

  final class Library private[Modules] (
      val pin: Pin,
      val fingerprint: String,
      private[Modules] val exports: Set[String],
      private[Modules] val content: Scope
  )

  def pins(modules: Map[String, Library]): List[Pin] =
    modules.valuesIterator.map(_.pin).toList.sortBy(_.module)

  def library(
      file: Source.Library,
      modules: Map[String, Library],
      fingerprint: String
  ): Either[List[Problem], Library] =
    val header   = Resolve.header(file.edition, file.version)
    val exports  = file.domains.map(_.name) ++ file.ports.map(_.name)
    val contents = scope(file.imports, file.domains, file.ports, modules, Some(file.module.text))
    (header, contents).mapN { (version, linked) =>
      new Library(
        Pin(file.module.text, version, file.digest),
        fingerprint,
        exports.map(_.text).toSet,
        linked
      )
    }.orDiagnostics

  final private case class Imported(local: Name, content: Scope)

  private def select(
      ref: Source.Import,
      modules: Map[String, Library]
  ): Checked[List[Imported]] =
    val selected = modules.get(ref.module.text).toValidNec(
      ref.module.error("V121", s"Unresolved import '${ref.module.text}'.")
    )
    selected.andThen: library =>
      val pin = library.pin
      val version = Validated.condNec(
        ref.version.text == pin.version.toString,
        (),
        ref.version.error(
          "V122",
          s"Expected ${pin.module} version ${ref.version.text}, found ${pin.version}."
        )
      )
      val scope = library.content
      val exports = ref.selections.traverse: item =>
        val name  = item.member.text
        val local = item.local
        val exported = Validated.condNec(
          library.exports(name),
          (),
          item.member.error(
            "V123",
            s"${pin.module} does not export '$name'.",
            "Available: " + library.exports.toList.sorted.mkString(", ")
          )
        )
        exported.as:
          val names = scope.names.get(name).map(local.text -> _).toMap
          val ports = scope.ports.filter(_.name.text == name).map(_.bind(local))
          val used  = names.values.toSet ++ ports.flatMap(_.shapes.flatMap(_.fields.map(_.kind)))
          Imported(
            local,
            Scope(
              names,
              used.iterator.flatMap(kind => scope.domains.get(kind).map(kind -> _)).toMap,
              ports
            )
          )
      version *> Resolve.unique(ref.selections.map(_.member)) *> exports

  private[vow] def scope(
      imports: List[Source.Import],
      types: List[Source.Domain],
      ports: List[Source.Port],
      modules: Map[String, Library],
      owner: Option[String]
  ): Checked[Scope] =
    val linked = Resolve.unique(imports.map(_.module)) *> imports.flatTraverse(select(_, modules))
    val locals = types.traverse(Resolve.domain)
    (linked, locals).tupled.andThen: (items, declarations) =>
      val importedNames = items.map(_.local)
      val importedPorts = items.flatMap(_.content.ports)
      val names = declarations.map((kind, _) => kind -> owner.fold(kind)(_ + "." + kind)).toMap ++
        items.flatMap(_.content.names)
      val domains =
        declarations.map((name, value) => names(name) -> value).toMap ++ items.flatMap(
          _.content.domains
        )
      val checked = ports.traverse: port =>
        Resolve.variants(port.variants, names).map: shapes =>
          val origin = owner.map(_ + "." + port.name.text)
          Channel(
            port.name,
            port.input,
            shapes.map(_.copy(owner = origin)),
            port.variants.map(_.name)
          )
      val typeNames = types.map(_.name)
      val portNames = ports.map(_.name)
      val unique =
        if owner.isDefined then Resolve.unique(importedNames ++ typeNames ++ portNames)
        else
          val distinct =
            Resolve.unique(importedNames) *> Resolve.unique(typeNames) *> Resolve.unique(portNames)
          distinct.andThen: _ =>
            Resolve.unique(importedNames ++ (typeNames ++ portNames).distinctBy(_.text))
      unique *> checked.map(channels => Scope(names, domains, channels ++ importedPorts))
