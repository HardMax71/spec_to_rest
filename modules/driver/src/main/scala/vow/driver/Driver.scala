package vow.driver

import cats.data.EitherT
import cats.effect.IO
import cats.effect.Resource
import cats.syntax.all.*
import vow.Compare
import vow.DecisionProof
import vow.FlowCompare
import vow.Inspect
import vow.Migration
import vow.Problem
import vow.Requirements
import vow.ScalaChecks
import vow.ScalaFlow
import vow.ScalaFlowMigration
import vow.ScalaTarget
import vow.Scenario
import vow.Verify
import vow.syntax.Format
import vow.syntax.Parser

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

object Driver:
  final private[driver] case class Input(path: String, text: String):
    def failure(issues: List[Problem]): Response =
      Response.problems(this, issues)

  private def buffer(stdin: Boolean): IO[Option[String]] =
    IO.blocking(Option.when(stdin)(new String(System.in.readAllBytes(), StandardCharsets.UTF_8)))

  private def open(path: String): IO[Workspace] =
    IO.blocking(Workspace.open(path))

  def format(path: String, checkOnly: Boolean, stdin: Boolean): IO[Response] =
    buffer(stdin).flatMap: content =>
      content.fold(read(path))(text => IO.pure(Input(path, text))).map: input =>
        Format(input.text) match
          case Left(problems)            => input.failure(problems)
          case Right(text) if !checkOnly => Response(0, text)
          case Right(text) if text + "\n" == input.text =>
            Response(0, s"PASS  $path\n\nFormatting is up to date.")
          case Right(_) => input.failure(List(Problem(
              "V502",
              vow.Position(1, 1),
              "Formatting differs.",
              s"Run vow fmt $path to see the formatted source."
            )))

  private def read(path: String): IO[Input] =
    IO.blocking(Input(path, Files.readString(Path.of(path), StandardCharsets.UTF_8)))

  private def source(path: String, stdin: Boolean): IO[Input] =
    buffer(stdin).flatMap(_.fold(read(path))(text => IO.pure(Input(path, text))))

  def inspect(path: String, stdin: Boolean, requirements: Boolean, budget: Int): IO[Response] =
    source(path, stdin).flatMap(input => analyze(input, budget, Some(requirements)))

  private def analyze(input: Input, budget: Int, inspect: Option[Boolean]): IO[Response] =
    import Parser.Kind
    val data = Some(input.text)
    Parser.kind(input.text) match
      case Kind.Flow =>
        FlowFile.open(input.path, budget, data).map:
          case Left(problem) => problem
          case Right(file) =>
            if inspect.isEmpty then file.completion(budget)
            else
              val declarations = file.flow.orderedActors.flatMap: (id, actor) =>
                val schema = actor.plan.schema
                def shapes(label: String, records: List[vow.Shape]): List[String] =
                  records.map(r =>
                    s"$label $id." + r.name + r.fields.map(f => s"${f.name}: ${f.kind}").mkString(
                      "(",
                      ", ",
                      ")"
                    )
                  )
                shapes("state", schema.states) ++ shapes("source", schema.inputs) ++ shapes(
                  "sink",
                  schema.requests
                )
              val prefix = if inspect.contains(true) then Nil else declarations
              Response(
                0,
                (prefix ++ List(Requirements.flow(file.flow), "SHA-256 " + file.digest)).mkString(
                  "\n"
                )
              )
      case Kind.Library => IO.blocking(Workspace.inspectLibrary(input, inspect.isEmpty))
      case Kind.Migration =>
        IO.pure(Parser.migration(input.text).fold(
          input.failure,
          spec =>
            Response(
              0,
              s"LIMITED  ${spec.module.text} v${spec.previous.text} -> v${spec.current.text}\n\nThe migration syntax is valid. The old and new decisions have not been compared.\nRun vow diff OLD.vow NEW.vow --migration ${input.path}"
            )
        ))
      case Kind.Events =>
        IO.pure(Parser.events(input.text).fold(
          input.failure,
          _ =>
            Response(
              0,
              s"LIMITED  ${input.path}\n\nThe event syntax is valid. No events were run.\nRun vow run PROCESS.vow ${input.path} to check the outcomes."
            )
        ))
      case Kind.Process =>
        inspect match
          case None => Workspace.verify(input, budget).fold(
              identity,
              result => checkProcess(input, result.checked)
            )
          case Some(requirements) =>
            IO.blocking:
              val workspace = Workspace.open(input.path, data)
              workspace.resolved.fold(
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
    (read(path), events.traverse(read)).parTupled.flatMap: (input, file) =>
      val result =
        for
          program <- Workspace.verify(input, budget)
          verified = program.checked
          _       <- EitherT.cond[IO](verified.proved, (), input.failure(verified.unresolved))
          trace <-
            EitherT.fromEither[IO](file.traverse(f => Parser.events(f.text).leftMap(f.failure)))
          log <- EitherT.fromEither[IO](Scenario.run(verified, trace, budget, explain).leftMap(
                   problems =>
                     file.fold(input.failure(problems))(_.failure(problems))
                 ))
        yield Response(0, log)
      result.merge

  def check(path: String, budget: Int, stdin: Boolean = false): IO[Response] =
    source(path, stdin).flatMap(input => analyze(input, budget, None))

  private def checkProcess(input: Input, checked: Verify.Checked): Response =
    if !checked.proved then input.failure(checked.unresolved)
    else
      val p = checked.plan
      def count(n: Int, label: String): String =
        if n == 1 then s"1 $label" else s"$n ${label}s"
      val declarations = List(
        Option.when(p.commitmentCount > 0)(count(p.commitmentCount, "commitment")),
        Option.when(p.scenarios.nonEmpty)(count(p.scenarios.size, "named example")),
        Option.when(p.histories.nonEmpty)(
          s"${p.histories.size} journal " + (if p.histories.size == 1 then "history"
                                             else "histories")
        )
      ).flatten
      val inputs       = count(checked.examined, "representative input")
      val title        = s"${p.module.text} v${p.version}"
      val expectations = p.rules.count(_.expectation)
      val scope = if expectations == 0 then s"Checked $inputs. No expectations were declared."
      else s"Checked ${count(expectations, "expectation")} across $inputs."
      val more = if declarations.isEmpty then ""
      else declarations.mkString("\nAlso checked ", ", ", ".")
      val method = if checked.solved.isEmpty then "" else "\nZ3 checked the typed inputs."
      Response(0, s"PASS  $title\n\nAll declared rules hold.\n$scope$more$method")

  def compare(
      previous: String,
      current: String,
      budget: Int,
      mapping: Option[String],
      all: Boolean
  ): IO[Response] =
    (read(previous), read(current)).parTupled.flatMap: (left, right) =>
      (Parser.kind(left.text), Parser.kind(right.text)) match
        case (Parser.Kind.Flow, Parser.Kind.Flow) if mapping.isEmpty =>
          FlowFile.compare(left, right, budget, all)
        case (Parser.Kind.Process, Parser.Kind.Process) if !all =>
          mapping.fold(diff(left, right, budget))(file =>
            migrate(left, right, budget, file, None)
          )
        case _ => IO.pure(Response(
            2,
            "Compare two processes or two flows. Use --all-inputs for flows and --migration for processes."
          ))

  private def comparison(report: Compare.Report): Response =
    Response(if report.broken then 1 else 0, report.render)

  private def diff(previous: Input, current: Input, budget: Int): IO[Response] =
    val compared =
      for
        left  <- Workspace.verify(previous, budget)
        right <- Workspace.verify(current, budget)
        report <-
          Z3.compare(left.checked, right.checked, budget).leftMap(p => current.failure(List(p)))
      yield comparison(report)
    compared.merge

  def converter(
      previous: String,
      current: String,
      budget: Int,
      path: Option[String],
      output: String,
      reconcile: Boolean
  ): IO[Response] =
    (read(previous), read(current)).parTupled.flatMap: (a, b) =>
      (Parser.kind(a.text), Parser.kind(b.text), path) match
        case (Parser.Kind.Process, Parser.Kind.Process, Some(mapping)) if !reconcile =>
          migrate(a, b, budget, mapping, Some(output))
        case (Parser.Kind.Flow, Parser.Kind.Flow, None) =>
          (
            FlowFile.open(previous, budget, Some(a.text)),
            FlowFile.open(current, budget, Some(b.text))
          ).tupled.flatMap:
            case (Left(problem), _) => IO.pure(problem)
            case (_, Left(problem)) => IO.pure(problem)
            case (Right(old), Right(fresh)) =>
              val completion = fresh.completion(budget)
              if completion.status != 0 then IO.pure(completion)
              else
                val change = Requirements.change(old.flow, fresh.flow)
                FlowCompare.migration(
                  old.flow,
                  fresh.flow,
                  budget,
                  all = true,
                  reconcile = reconcile && change.nonEmpty
                ) match
                  case Left(error) => IO.pure(Response(error.status, error.render))
                  case Right(FlowCompare.Comparison(result, relation)) =>
                    val generated = new ScalaFlowMigration(
                      old.flow,
                      relation,
                      old.digest,
                      fresh.digest,
                      budget,
                      change.nonEmpty
                    )
                    val report = change.fold(result.text)(text => "RECONCILE | " + text)
                    publish(output, generated.files, "BUILT", List(report, generated.scope))
        case _ => IO.pure(Response(
            2,
            "Use two flows or two processes followed by a migration. Only flows accept --reconcile."
          ))

  private def migrate(
      previous: Input,
      current: Input,
      budget: Int,
      path: String,
      destination: Option[String]
  ): IO[Response] =
    val result =
      for
        left  <- Workspace.verify(previous, budget)
        right <- Workspace.verify(current, budget)
        file  <- EitherT.liftF[IO, Response, Input](read(path))
        spec  <- EitherT.fromEither[IO](Parser.migration(file.text).leftMap(file.failure))
        mapping <- EitherT.fromEither[IO](
                     Migration.resolve(left.checked, right.checked, spec).leftMap(file.failure)
                   )
        verified <- Z3.migrate(mapping, spec.module, budget).leftMap(file.failure)
      yield (file, verified)
    result.value.flatMap:
      case Left(error) => IO.pure(error)
      case Right((file, verified)) =>
        val report = verified.report
        destination match
          case None => IO.pure(comparison(report))
          case Some(folder) =>
            verified.generate(budget) match
              case Left(problem) => IO.pure(file.failure(List(problem)))
              case Right(None)   => IO.pure(comparison(report))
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
    read(path).flatMap: source =>
      Parser.kind(source.text) match
        case Parser.Kind.Flow =>
          if artifact == Artifact.Experimental then
            IO.pure(Response(2, "Use --experimental with a single process."))
          else
            FlowFile.open(path, budget, Some(source.text), artifact == Artifact.WithProof).flatMap:
              case Left(error) => IO.pure(error)
              case Right(file) =>
                val report = file.completion(budget, artifact == Artifact.WithProof)
                if report.status != 0 then IO.pure(report)
                else
                  val files =
                    new ScalaFlow(file.flow, file.digest).emit(artifact == Artifact.Tests, budget)
                  val proof = Option.when(artifact == Artifact.WithProof)(ScalaTarget.Module(
                    "Vow_Population.thy",
                    report.text
                  ))
                  publish(output, files ++ proof ++ file.certificates, artifact.status, Nil)
        case Parser.Kind.Process => buildProcess(source, budget, output, artifact)
        case other => IO.pure(Response(
            2,
            s"Cannot build $other alone. Build a process or flow, or use emit-migration for a converter."
          ))

  private def buildProcess(
      source: Input,
      budget: Int,
      output: String,
      artifact: Artifact
  ): IO[Response] =
    Workspace.verify(source, budget).subflatMap: result =>
      artifact.emit(result.checked, result.linked, source.text, budget).leftMap(source.failure)
        .map(modules => (result.checked, modules))
    .value.flatMap:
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
      final case class Staged(temporary: Path, destination: Path)
      def stage(module: ScalaTarget.Module): Resource[IO, Staged] =
        val allocate = IO.blocking(Files.createTempFile(folder, ".vow-", ".part"))
        Resource.make(allocate)(f => IO.blocking(Files.deleteIfExists(f)).void).evalMap: tmp =>
          IO.blocking:
            val _ = Files.writeString(tmp, module.source, StandardCharsets.UTF_8)
            Staged(tmp, folder.resolve(module.filename))

      modules.traverse(stage).use: staged =>
        IO.blocking:
          staged.find(file =>
            Files.isDirectory(file.destination) || Files.isSymbolicLink(file.destination)
          ) match
            case Some(Staged(_, path)) if Files.isSymbolicLink(path) =>
              Response(4, s"V004: Refusing to replace symbolic link: $path")
            case Some(Staged(_, path)) => Response(4, s"V004: Output path is a directory: $path")
            case None =>
              val written = staged.map: outputFile =>
                val file = Files.move(
                  outputFile.temporary,
                  outputFile.destination,
                  StandardCopyOption.ATOMIC_MOVE,
                  StandardCopyOption.REPLACE_EXISTING
                )
                s"$status $file"
              Response(0, (before ++ written ++ after).mkString("\n"))
