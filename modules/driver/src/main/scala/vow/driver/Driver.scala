package vow.driver

import cats.effect.IO
import cats.effect.Resource
import cats.syntax.all.*
import vow.Compare
import vow.DecisionProof
import vow.Inspect
import vow.Migration
import vow.Problem
import vow.Requirements
import vow.ScalaChecks
import vow.ScalaFlow
import vow.ScalaTarget
import vow.Scenario
import vow.Verify
import vow.syntax.Format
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
  final private[driver] case class Input(path: String, text: String):
    def failure(issues: List[Problem]): Response =
      val lines = text.linesIterator.toVector
      val status =
        if issues.forall(p => Set("V202", "V206", "V207", "V301", "V304").contains(p.code)) then 3
        else 1
      val details = issues.sortBy(p => (p.at.line, p.at.column)).map: p =>
        val line   = lines.lift(p.at.line - 1).getOrElse("").replace('\t', ' ')
        val start  = (p.at.column - 70).max(0).min(line.length)
        val marker = " " * (p.at.column - start - 1).min(140)
        val code   = line.slice(start, start + 140)
        val reason = s"$path:${p.at.line}:${p.at.column}: ${p.code} ${p.message}"
        List(reason, s"  $code", s"  $marker^", p.hint).filter(_.nonEmpty).mkString("\n")
      Response(status, details.mkString("\n\n"))

  private def buffer(stdin: Boolean): IO[Option[String]] =
    IO.blocking(Option.when(stdin)(new String(System.in.readAllBytes(), StandardCharsets.UTF_8)))

  private def open(path: String): IO[Workspace] =
    IO.blocking(Workspace.open(path))

  def format(path: String, checkOnly: Boolean, stdin: Boolean): IO[Response] =
    buffer(stdin).flatMap: content =>
      content.fold(read(path))(text => IO.pure(Input(path, text))).map: input =>
        Format(path, input.text) match
          case Left(problems)                           => input.failure(problems)
          case Right(text) if !checkOnly                => Response(0, text)
          case Right(text) if text + "\n" == input.text => Response(0, s"OK $path")
          case Right(_)                                 => Response(1, s"$path:1:1: V502 Formatting differs. Run vow fmt $path.")

  private def read(path: String): IO[Input] =
    IO.blocking(Input(path, Files.readString(Path.of(path), StandardCharsets.UTF_8)))

  def inspect(path: String, stdin: Boolean, requirements: Boolean, budget: Int): IO[Response] =
    buffer(stdin).flatMap: data =>
      if path.endsWith(".flow") then
        FlowFile.open(path, budget, data).map(_.fold(
          identity,
          file =>
            Response(0, Requirements.flow(file.flow) + "\nSHA-256 " + file.digest)
        ))
      else
        IO.blocking:
          Workspace.open(path, data).resolved.fold(
            identity,
            linked =>
              val warning = linked.pending.fold("")(message => s"UNLOCKED | $message\n")
              val info =
                if requirements then Requirements.process(linked.plan) else Inspect(linked.plan)
              Response(0, warning + info)
          )

  def lock(path: String): IO[Response] =
    open(path).flatMap: workspace =>
      workspace.resolved match
        case Left(error) => IO.pure(error)
        case Right(linked) if linked.plan.dependencies.isEmpty =>
          IO.pure(Response(0, "No imports to lock."))
        case Right(linked) =>
          val lock = workspace.lock.toAbsolutePath
          val file = ScalaTarget.Module(lock.getFileName.toString, linked.lock)
          publish(
            lock.getParent.toString,
            List(file),
            "LOCKED",
            linked.plan.dependencies.map(_.render)
          )

  def run(
      path: String,
      events: Option[String],
      budget: Int,
      explain: Boolean = false
  ): IO[Response] =
    (open(path), events.traverse(read)).parMapN: (input, file) =>
      val result =
        for
          verified <- input.checked(budget)
          _        <- Either.cond(verified.proved, (), input.failure(verified.unresolved))
          trace    <- file.traverse(f => Parser.events(f.text).leftMap(f.failure))
          log <- Scenario.run(verified, trace, budget, explain).leftMap(problems =>
                   file.fold(input.failure(problems))(_.failure(problems))
                 )
        yield Response(0, log)
      result.merge

  def check(path: String, budget: Int, stdin: Boolean = false): IO[Response] =
    buffer(stdin).flatMap(data => IO.blocking(Workspace.open(path, data))).map: input =>
      input.checked(budget).fold(
        identity,
        checked =>
          if !checked.proved then input.failure(checked.unresolved)
          else
            val p = checked.plan
            def count(n: Int, label: String): String =
              if n == 1 then s"1 $label" else s"$n ${label}s"
            val checks = List(
              Some(count(p.rules.count(_.expectation), "expectation")),
              Option.when(p.commitmentCount > 0)(count(p.commitmentCount, "commitment")),
              Option.when(p.scenarios.nonEmpty)(count(p.scenarios.size, "named example")),
              Option.when(p.histories.nonEmpty)(
                s"${p.histories.size} journal " + (if p.histories.size == 1 then "history"
                                                   else "histories")
              ),
              Some(count(checked.examined, "representative input"))
            ).flatten.mkString(" | ")
            Response(
              0,
              s"OK ${p.module.text} v${p.version} | $checks | all typed handler cases"
            )
      )

  def diff(previous: String, current: String, budget: Int): IO[Response] =
    (open(previous), open(current)).parMapN: (a, b) =>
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
    (open(previous), open(current), read(path)).parTupled.flatMap: (a, b, file) =>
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
          destination match
            case None => IO.pure(Response(if report.broken then 1 else 0, report.render))
            case Some(folder) =>
              verified.generate(budget) match
                case Left(problem) => IO.pure(file.failure(List(problem)))
                case Right(None)   => IO.pure(Response(1, report.render))
                case Right(Some(generated)) =>
                  publish(folder, generated.files, "BUILT", List(report.render))

  enum Artifact(val status: String) derives CanEqual:
    case WithProof    extends Artifact("BUILT")
    case Decision     extends Artifact("BUILT")
    case Experimental extends Artifact("EXPERIMENTAL")
    case Tests        extends Artifact("GENERATED")

    def emit(
        checked: Verify.Checked,
        linked: Workspace.Linked,
        text: String,
        budget: Int
    ): Either[List[Problem], List[ScalaTarget.Module]] =
      this match
        case Tests => ScalaChecks.emit(checked, budget).map(List(_))
        case Decision | WithProof =>
          ScalaTarget.build(checked, budget, selector = this == WithProof).map: built =>
            if this == WithProof then
              built.files ++ DecisionProof(checked.plan, built.code, linked.source, text)
            else built.files
        case Experimental => ScalaTarget.emit(checked, experimental = true).map(List(_))

  def build(path: String, budget: Int, output: String, artifact: Artifact): IO[Response] =
    if path.endsWith(".flow") then
      if artifact == Artifact.Experimental || artifact == Artifact.WithProof then
        IO.pure(Response(
          2,
          "Use --proof or --experimental with a .vow process. Use explore or verify for flow proofs."
        ))
      else
        FlowFile.open(path, budget).flatMap:
          case Left(error) => IO.pure(error)
          case Right(file) =>
            val files =
              new ScalaFlow(file.flow, file.digest).emit(artifact == Artifact.Tests, budget)
            publish(output, files, artifact.status, Nil)
    else
      open(path).flatMap: input =>
        val result =
          for
            checked <- input.checked(budget)
            linked  <- input.resolved
            modules <-
              artifact.emit(checked, linked, input.input.text, budget).leftMap(input.failure)
          yield (checked, modules)
        result match
          case Left(error) => IO.pure(error)
          case Right((checked, modules)) =>
            publish(output, modules, artifact.status, Nil, checked.unresolved.map(_.message))

  private def publish(
      output: String,
      modules: List[ScalaTarget.Module],
      status: String,
      before: List[String],
      after: List[String] = Nil
  ): IO[Response] =
    IO.blocking(Files.createDirectories(Path.of(output))).flatMap: folder =>
      val files = modules.map(module => folder.resolve(module.filename) -> module.source)
      def stage(file: (Path, String)): Resource[IO, (Path, Path)] =
        val allocate = IO.blocking(Files.createTempFile(folder, ".vow-", ".part"))
        Resource.make(allocate)(f => IO.blocking(Files.deleteIfExists(f)).void).evalMap: tmp =>
          IO.blocking:
            val _ = Files.writeString(tmp, file._2, StandardCharsets.UTF_8)
            tmp -> file._1

      files.traverse(stage).use: staged =>
        IO.blocking:
          staged.find(pair => Files.isDirectory(pair._2) || Files.isSymbolicLink(pair._2)) match
            case Some((_, path)) if Files.isSymbolicLink(path) =>
              Response(4, s"V004: Refusing to replace symbolic link: $path")
            case Some((_, path)) => Response(4, s"V004: Output path is a directory: $path")
            case None =>
              val written = staged.map: (tmp, dest) =>
                val file = Files.move(
                  tmp,
                  dest,
                  StandardCopyOption.ATOMIC_MOVE,
                  StandardCopyOption.REPLACE_EXISTING
                )
                s"$status $file"
              Response(0, (before ++ written ++ after).mkString("\n"))
