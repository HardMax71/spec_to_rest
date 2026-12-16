package vow.driver

import cats.data.EitherT
import cats.effect.IO
import cats.syntax.all.*
import vow.Modules
import vow.Plan
import vow.Problem
import vow.Resolve
import vow.Source
import vow.Verify
import vow.driver.Driver.Input
import vow.syntax.Parser

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import scala.annotation.tailrec

private[driver] object Workspace:
  final case class Verified(linked: Linked, checked: Verify.Checked)

  def verify(input: Input, budget: Int): EitherT[IO, Response, Verified] =
    EitherT.liftF[IO, Response, Workspace](IO.blocking(open(input.path, Some(input.text)))).flatMap(
      _.verify(budget)
    )

  final case class Linked(
      plan: Plan,
      lock: String,
      pending: Option[String],
      source: Source.File,
      fingerprint: String
  )

  private enum Task:
    case Load(parent: Input, ref: Source.Import)
    case Finish(input: Input, library: Source.Library)

  def open(path: String, buffer: Option[String] = None): Workspace =
    val file  = Path.of(path)
    val root  = file.toAbsolutePath.getParent.toRealPath()
    val input = Input(path, buffer.getOrElse(Files.readString(file)))
    val lock  = file.resolveSibling(file.getFileName.toString + ".lock")
    val resolved = Parser.parse(input.text).leftMap(input.failure).flatMap: source =>
      for
        modules <- dependencies(root, input, source.module, source.imports)
        pins     = Modules.pins(modules)
        contents = pins.map(_.render).mkString("vow-lock 1\n", "\n", "\n")
        digest =
          if pins.isEmpty then source.digest else Parser.digest(source.digest + "\n" + contents)
        plan  <- Resolve.link(source, modules, digest).leftMap(input.failure)
        tokens = Parser.fingerprint(input.text) :: pins.map(p => modules(p.module).fingerprint)
      yield Linked(
        plan,
        contents,
        review(lock, pins, contents),
        source,
        Parser.digest(tokens.mkString("\n"))
      )
    new Workspace(input, lock, resolved)

  private def review(lock: Path, pins: List[Modules.Pin], expected: String): Option[String] =
    if pins.isEmpty then None
    else if Files.isSymbolicLink(lock) || !Files.isRegularFile(lock) then
      Some(s"Missing dependency lock: $lock.")
    else
      val actual = new String(Files.readAllBytes(lock), StandardCharsets.UTF_8)
      Option.when(actual != expected):
        val saved   = actual.linesIterator.toSet
        val changed = pins.filterNot(p => saved(p.render)).map(_.module)
        val details = if changed.isEmpty then "" else " Review: " + changed.mkString(", ") + "."
        s"Stale dependency lock: $lock.$details"

  def inspectLibrary(input: Input, checking: Boolean): Response =
    val file = Path.of(input.path).toAbsolutePath.normalize()
    val result =
      for
        source  <- Parser.library(input.text).leftMap(input.failure)
        relative = libraryPath(source.module.text, source.version.text)
        _ <- Either.cond(
               file.endsWith(relative),
               (),
               input.failure(List(source.module.error(
                 "V121",
                 s"Library path does not match ${source.module.text} version ${source.version.text}.",
                 s"Save the library as $relative under the project root."
               )))
             )
        root    = (1 to relative.getNameCount).foldLeft(file)((dir, _) => dir.getParent)
        loaded <- dependencies(root.toRealPath(), input, source.module, source.imports)
        linked <-
          Modules.library(source, loaded, Parser.fingerprint(input.text)).leftMap(input.failure)
      yield
        val report = Response(
          0,
          ("LIBRARY " + linked.pin.render :: (source.domains.map(d =>
            "type " + d.name.text
          ) ++ source
            .ports.map(p => (if p.input then "source " else "sink ") + p.name.text))).mkString("\n")
        )
        if checking then
          Response(
            0,
            s"PASS  ${source.module.text} v${source.version.text}\n\nThe library names and types are valid. Check each importing process separately."
          )
        else report
    result.merge

  private def libraryPath(module: String, version: String): Path =
    Path.of(module.replace('.', '/') + s".v$version.vow")

  private def dependencies(
      root: Path,
      input: Input,
      module: vow.Name,
      imports: List[Source.Import]
  ): Either[Response, Map[String, Modules.Library]] =
    type Loaded = Map[String, Modules.Library]
    @tailrec
    def visit(todo: List[Task], active: List[String], loaded: Loaded): Either[Response, Loaded] =
      todo match
        case Nil => Right(loaded)
        case Task.Load(parent, ref) :: rest =>
          val name = ref.module.text
          if active.contains(name) then
            val chain = (name :: active).reverse.mkString(" -> ")
            Left(parent.failure(List(ref.module.error("V124", s"Import cycle: $chain."))))
          else if loaded.contains(name) then visit(rest, active, loaded)
          else
            library(root, parent, ref) match
              case Left(error) => Left(error)
              case Right((source, content)) =>
                val children = content.imports.map(Task.Load(source, _))
                visit(children ::: Task.Finish(source, content) :: rest, name :: active, loaded)
        case Task.Finish(source, content) :: rest =>
          Modules.library(content, loaded, Parser.fingerprint(source.text)) match
            case Left(errors) => Left(source.failure(errors))
            case Right(linked) =>
              visit(rest, active.drop(1), loaded.updated(linked.pin.module, linked))
    visit(imports.map(Task.Load(input, _)), List(module.text), Map.empty)

  private def library(
      root: Path,
      parent: Input,
      ref: Source.Import
  ): Either[Response, (Input, Source.Library)] =
    val version  = ref.version.text
    val relative = libraryPath(ref.module.text, version)
    val path     = root.resolve(relative)
    if !version.toIntOption.exists(_ > 0) then
      Left(parent.failure(List(ref.version.error("V003", "Expected a positive module version."))))
    else
      val resolved =
        Option.when(Files.isRegularFile(path))(path.toRealPath()).filter(_.startsWith(root))
      resolved.toRight(parent.failure(List(ref.module.error(
        "V121",
        s"Cannot load local module '${ref.module.text}'.",
        s"Expected $relative under $root."
      ))))
        .flatMap(real => parseLibrary(real, ref))

  private def parseLibrary(
      path: Path,
      ref: Source.Import
  ): Either[Response, (Input, Source.Library)] =
    val version = ref.version.text
    val input   = Input(path.toString, Files.readString(path))
    Parser.library(input.text).leftMap(input.failure).flatMap: source =>
      if source.module.text != ref.module.text then
        Left(input.failure(List(source.module.error(
          "V125",
          s"Expected module ${ref.module.text}."
        ))))
      else if source.version.text != version then
        Left(input.failure(List(source.version.error(
          "V122",
          s"Expected ${ref.module.text} version $version."
        ))))
      else Right(input -> source)

final private[driver] class Workspace private (
    val input: Input,
    val lock: Path,
    val resolved: Either[Response, Workspace.Linked]
):
  def failure(problems: List[Problem]): Response =
    input.failure(problems)

  def checked(budget: Int): Either[Response, Verify.Checked] =
    ready.flatMap(linked => Verify(linked.plan, budget).leftMap(failure))

  def verify(budget: Int): EitherT[IO, Response, Workspace.Verified] =
    for
      linked   <- EitherT.fromEither[IO](ready)
      coverage <- EitherT(Z3.cover(linked.plan, budget)).leftMap(problem => failure(List(problem)))
      checked <-
        EitherT.fromEither[IO](Verify.check(linked.plan, budget, coverage).leftMap(failure))
    yield Workspace.Verified(linked, checked)

  private def ready: Either[Response, Workspace.Linked] =
    resolved.flatMap: linked =>
      linked.pending match
        case None => Right(linked)
        case Some(reason) =>
          Left(failure(List(linked.plan.module.error(
            "V126",
            reason,
            s"Review 'vow inspect ${input.path}' and run 'vow lock ${input.path}' to accept the current libraries."
          ))))
