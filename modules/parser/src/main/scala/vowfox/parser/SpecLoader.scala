package vowfox.parser

import cats.data.EitherT
import cats.effect.IO
import cats.syntax.traverse.*
import vowfox.ir.SourceFiles
import vowfox.ir.generated.VowfoxGenerated.*

import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.Paths
import java.util.IdentityHashMap
import scala.collection.mutable

object SpecLoader:
  final case class Problem(code: String, message: String, span: Option[span_t])
  final case class Result(files: SourceFiles, value: Either[List[Problem], ServiceIRFull])

  def load(file: String, allowImports: Boolean = true): IO[Result] =
    IO.defer(new Loader(allowImports, Map.empty, (_, _, _) => ()).load(file))

  // The editor supplies unsaved buffers under canonical paths. Keep recovery
  // trees for navigation only. No tree with syntax errors can enter the IR.
  def inspect(
      file: Path,
      buffers: Map[Path, String],
      allowImports: Boolean
  )(parsed: (Path, String, ParseResult) => Unit): IO[Result] =
    IO.defer(new Loader(allowImports, buffers, parsed).load(file.toString))

  private type Read[A] = EitherT[IO, List[Problem], A]
  final private case class Request(name: String, span: Option[SpanT], parents: List[Path]):
    def chain: String =
      (parents.reverse.map(_.toString) :+ name).mkString(" -> ")

    def failure(reason: String): List[Problem] =
      val code = if parents.isEmpty then "read" else "import"
      List(Problem(code, s"$reason: $chain", span))

  final private case class UnitData(ir: ServiceIRFull, names: Set[String], types: Set[String])

  final private class Loader(
      allowImports: Boolean,
      buffers: Map[Path, String],
      parsed: (Path, String, ParseResult) => Unit
  ):
    private val sources = new IdentityHashMap[span_t, String]()
    private val files   = SourceFiles.from(span => Option(sources.get(span)))
    private val units   = mutable.LinkedHashMap.empty[Path, UnitData]

    def load(file: String): IO[Result] =
      visit(Request(file, None, Nil)).value.map: root =>
        val ir = root.flatMap: path =>
          val dependencies =
            units.iterator.collect { case (p, unit) if !p.equals(path) => unit.ir }.toList
          Exports.merge(units(path).ir, dependencies, files, file)
        Result(files, ir.map(Builder.finish(_, mergePreamble = true)))

    private def read[A](request: Request)(body: => A): Read[A] =
      EitherT(IO.blocking(body).attempt.map(_.left.map {
        case _: NoSuchFileException => request.failure("File not found")
        case e                      => request.failure(s"Cannot read file (${e.getMessage})")
      }))

    private def resolve(path: Path): Path =
      val absolute = path.toAbsolutePath.normalize()
      if buffers.contains(absolute) && !Files.exists(path) then absolute else path.toRealPath()

    private def visit(request: Request): Read[Path] =
      val resolved = read(request)(Paths.get(request.name)).flatMap: path =>
        request.parents match
          case Nil => read(request)(resolve(path))
          case _ if path.isAbsolute || request.name.isEmpty =>
            EitherT.leftT[IO, Path](request.failure("Expected a relative import path"))
          case parent :: _ => read(request)(resolve(parent.resolveSibling(path)))
      resolved.flatMap: path =>
        if request.parents.contains(path) then
          EitherT.leftT(request.failure("Import cycle"))
        else if units.contains(path) then EitherT.rightT(path)
        else
          for
            regular <- read(request)(buffers.contains(path) || Files.isRegularFile(path))
            _       <- EitherT.cond[IO](regular, (), request.failure("Expected a regular spec file"))
            text    <- read(request)(buffers.getOrElse(path, Files.readString(path)))
            unit    <- parse(request, path, text)
            _       <- EitherT.liftF[IO, List[Problem], Unit](IO.delay(units.update(path, unit)))
          yield path

    private def parse(request: Request, path: Path, text: String): Read[UnitData] =
      def record(span: SpanT): Unit =
        if request.parents.nonEmpty then
          val _ = sources.put(span, path.toString)
      for
        spec <- EitherT.liftF[IO, List[Problem], ParseResult](IO.delay {
                  val result = Parse.recovering(text)
                  parsed(path, text, result)
                  result
                })
        // Complete import declarations can still supply editor symbols while
        // an unrelated edit in the root file is incomplete.
        _ <- EitherT.liftF[IO, List[Problem], Unit](
               IO.whenA(buffers.nonEmpty && allowImports && spec.errors.nonEmpty)(
                 Builder.imports(spec.tree).traverse { case (name, span) =>
                   visit(Request(name, Some(span), path :: request.parents)).value.void
                 }.void
               )
             )
        _ <- EitherT.cond[IO](
               spec.errors.isEmpty,
               (),
               spec.errors.map { e =>
                 val at = SpanT(e.line, e.column, e.line, e.column)
                 record(at)
                 Problem("parse", e.message, Some(at))
               }
             )
        imports = Builder.imports(spec.tree)
        children <- imports.traverse { case (name, span) =>
                      record(span)
                      if !allowImports then
                        EitherT.leftT[IO, Path](List(Problem(
                          "import",
                          "Imports are unavailable for single-file inputs",
                          Some(span)
                        )))
                      else visit(Request(name, Some(span), path :: request.parents))
                    }
        ir <- EitherT(IO.delay(Builder.buildUnit(spec.tree, record).left.map { error =>
                error.span.foreach(record)
                List(Problem("build", s"Build error: ${error.message}", error.span))
              }))
        names = children.iterator.flatMap(child => units(child).names).toSet ++ Exports.names(ir)
        types =
          children.iterator.flatMap(child => units(child).types).toSet ++ Exports.typeNames(ir)
        errors = if request.parents.isEmpty then Nil else Exports.checkClosed(ir, names, types)
        _     <- EitherT.cond[IO](errors.isEmpty, (), errors)
      yield UnitData(ir.copy(b = imports.map(_._1)), names, types)
