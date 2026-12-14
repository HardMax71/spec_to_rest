package vow.driver

import cats.effect.IO
import cats.effect.Resource
import cats.syntax.all.*
import vow.Compare
import vow.Migration
import vow.Problem
import vow.Resolve
import vow.ScalaChecks
import vow.ScalaTarget
import vow.Verify
import vow.syntax.Parser

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

final case class Response(status: Int, text: String):
  def ascii: String =
    text.flatMap: c =>
      if c == '\n' || (c >= ' ' && c <= '~') then c.toString else f"\\u${c.toInt}%04x"

object Driver:
  final private case class Input(path: String, text: String):
    def failure(issues: List[Problem]): Response =
      val lines = text.linesIterator.toVector
      val status =
        if issues.forall(p => Set("V202", "V206", "V301", "V304").contains(p.code)) then 3 else 1
      val details = issues.sortBy(p => (p.at.line, p.at.column)).map: p =>
        val line   = lines.lift(p.at.line - 1).getOrElse("").replace('\t', ' ')
        val start  = (p.at.column - 70).max(0).min(line.length)
        val marker = " " * (p.at.column - start - 1).min(140)
        val code   = line.slice(start, start + 140)
        val reason = s"$path:${p.at.line}:${p.at.column}: ${p.code} ${p.message}"
        List(reason, s"  $code", s"  $marker^", p.hint).filter(_.nonEmpty).mkString("\n")
      Response(status, details.mkString("\n\n"))

    def checked(budget: Int): Either[Response, Verify.Checked] =
      Parser.parse(text).flatMap(Resolve.apply).flatMap(Verify(_, budget)).leftMap(failure)

  private def read(path: String): IO[Input] =
    IO.blocking(Input(path, Files.readString(Path.of(path), StandardCharsets.UTF_8)))

  def check(path: String, budget: Int): IO[Response] =
    read(path).map: input =>
      input.checked(budget).fold(
        identity,
        checked =>
          if !checked.proved then input.failure(checked.unresolved)
          else
            val p      = checked.plan
            val claims = p.rules.count(_.expectation)
            Response(
              0,
              s"OK ${p.module.text} v${p.version} | $claims expectations | ${checked.examined} representative inputs | all typed handler cases"
            )
      )

  def diff(previous: String, current: String, budget: Int): IO[Response] =
    (read(previous), read(current)).parMapN: (a, b) =>
      val compared =
        for
          left   <- a.checked(budget)
          right  <- b.checked(budget)
          report <- Compare(left, right, budget).leftMap(p => b.failure(List(p)))
        yield Response(if report.broken then 1 else 0, report.render)
      compared.merge

  def migrate(
      previous: String,
      current: String,
      budget: Int,
      path: String,
      destination: Option[String]
  ): IO[Response] =
    (read(previous), read(current), read(path)).parTupled.flatMap: (a, b, file) =>
      val result =
        for
          left     <- a.checked(budget)
          right    <- b.checked(budget)
          spec     <- Parser.migration(file.text).leftMap(file.failure)
          verified <- Migration.check(left, right, spec, budget).leftMap(file.failure)
        yield verified
      result match
        case Left(error) => IO.pure(error)
        case Right(verified) =>
          val report = verified.report
          val output = destination.flatMap(folder => verified.converter.map(folder -> _))
          output match
            case None => IO.pure(Response(if report.broken then 1 else 0, report.render))
            case Some((folder, module)) =>
              publish(folder, module).map(file => Response(0, s"${report.render}\nBUILT $file"))

  enum Artifact(val status: String) derives CanEqual:
    case Decision     extends Artifact("BUILT")
    case Experimental extends Artifact("EXPERIMENTAL")
    case Tests        extends Artifact("GENERATED")

    def emit(checked: Verify.Checked, budget: Int): Either[List[Problem], ScalaTarget.Module] =
      this match
        case Tests        => ScalaChecks.emit(checked, budget)
        case Decision     => ScalaTarget.emit(checked, experimental = false)
        case Experimental => ScalaTarget.emit(checked, experimental = true)

  def build(path: String, budget: Int, output: String, artifact: Artifact): IO[Response] =
    read(path).flatMap: input =>
      val result =
        for
          checked <- input.checked(budget)
          module  <- artifact.emit(checked, budget).leftMap(input.failure)
        yield (checked, module)
      result match
        case Left(error) => IO.pure(error)
        case Right((checked, module)) =>
          publish(output, module).map: destination =>
            val remaining = checked.unresolved.map(_.message)
            Response(0, (s"${artifact.status} $destination" :: remaining).mkString("\n"))

  private def publish(output: String, module: ScalaTarget.Module): IO[Path] =
    val allocate = IO.blocking:
      val folder = Files.createDirectories(Path.of(output))
      Files.createTempFile(folder, ".vow-", ".part")
    Resource.make(allocate)(f => IO.blocking(Files.deleteIfExists(f)).void).use: tmp =>
      IO.blocking:
        val _ = Files.writeString(tmp, module.source, StandardCharsets.UTF_8)
        Files.move(
          tmp,
          tmp.resolveSibling(module.filename),
          StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING
        )
