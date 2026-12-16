package vow.driver

import cats.data.EitherT
import cats.effect.IO
import cats.syntax.all.*
import vow.Explore
import vow.Flow
import vow.FlowCompare
import vow.ScalaTarget
import vow.Temporal
import vow.syntax.Parser

import java.nio.file.Files
import java.nio.file.Path

final private[driver] case class FlowFile(
    flow: Flow,
    digest: String,
    certificates: List[ScalaTarget.Module]
):
  private def check(
      source: Driver.Input,
      budget: Int,
      proof: Boolean
  ): EitherT[IO, Response, FlowFile] =
    flow.assertions.zipWithIndex.traverse: (assertion, index) =>
      for
        count <- EitherT.fromEither[IO](assertion.count.traverse(n =>
                   n.text.toIntOption.filter(_ > 0).toRight(source.failure(List(n.error(
                     "V412",
                     "Expected a positive case count."
                   ))))
                 ))
        report <- Tlc.verify(
                    flow,
                    count.getOrElse(1),
                    budget,
                    assertion.formula,
                    Option.when(proof)(digest),
                    all = true
                  ).leftMap(source.failure)
        _ <- EitherT.cond[IO](
               report.status == 0,
               (),
               FlowFile.property(
                 report,
                 assertion.text,
                 assertion.formula,
                 Some(source.path)
               )
             )
      yield Option.when(proof):
        val name = s"Vow_Check_${index + 1}"
        ScalaTarget.Module(
          name + ".thy",
          report.text.replace("theory Vow_Temporal", "theory " + name)
        )
    .map(results => copy(certificates = results.flatten))

  def completion(budget: Int, proof: Boolean = false): Response =
    val result = Explore(flow, budget, Option.when(proof)(digest), None, all = true)
    val notes = if proof || flow.assertions.isEmpty || result.status != 0 then ""
    else flow.assertions.map(a => "  " + a.text).mkString("\n\nThese properties hold\n", "\n", "")
    Response(result.status, result.render + notes)

private[driver] object FlowFile:
  private def response(result: Explore.Report): Response =
    Response(result.status, result.render)

  private def property(
      result: Explore.Report,
      query: String,
      formula: vow.Source.Formula,
      file: Option[String] = None
  ): Response =
    val at            = formula.name.at
    val path          = file.fold("")(name => s"\n  --> $name:${at.line}:${at.column}")
    val meaning       = Temporal.meaning(formula).fold("")(description => s"\n\n$description")
    val (title, body) = result.render.span(_ != '\n')
    Response(result.status, s"$title$path$meaning\n\n  $query$body")

  def open(
      path: String,
      budget: Int,
      buffer: Option[String] = None,
      proof: Boolean = false
  ): IO[Either[Response, FlowFile]] =
    IO.blocking:
      val file   = Path.of(path)
      val root   = file.toAbsolutePath.getParent.toRealPath()
      val source = Driver.Input(path, buffer.getOrElse(Files.readString(file)))
      for
        spec <- Parser.network(source.text).leftMap(source.failure)
        _ <- Either.cond(
               spec.actors.size <= budget,
               (),
               Response(
                 3,
                 s"""INCONCLUSIVE V403  ${spec.name.text}
                    |
                    |The analysis stopped before checking the flow.
                    |
                    |  Participants  ${spec.actors.size}
                    |  Budget        $budget
                    |
                    |${
                     if budget < vow.Verify.DefaultBudget then
                       s"Run again without --budget $budget."
                     else "Increase --budget to check this flow."
                   }""".stripMargin
               )
             )
        files <- spec.actors.distinctBy(_.file.text).traverse: participant =>
                   val id    = participant.file.text
                   val local = root.resolve(id + ".vow")
                   if Files.isSymbolicLink(local) || !Files.isRegularFile(local) then
                     Left(source.failure(List(participant.file.error(
                       "V401",
                       s"Expected a local file $id.vow beside this flow."
                     ))))
                   else
                     Right(id -> Workspace.open(local.toString))
      yield (source, spec, files)
    .flatMap: loaded =>
      EitherT.fromEither[IO](loaded).flatMap: (source, spec, files) =>
        files.traverse: (id, workspace) =>
          workspace.verify(budget).subflatMap: program =>
            Either.cond(
              program.checked.proved,
              id -> Flow.Module(program.checked, program.linked.fingerprint),
              workspace.failure(program.checked.unresolved)
            )
        .flatMap: verified =>
          val modules = verified.toMap
          EitherT.fromEither[IO](Flow.link(spec, modules).leftMap(source.failure)).flatMap:
            linked =>
              val pins =
                spec.actors.map(p => p.actor.text + " " + modules(p.file.text).checked.plan.digest)
              val digest = Parser.digest((Parser.digest(source.text) :: pins).mkString("\n"))
              FlowFile(linked, digest, Nil).check(source, budget, proof)
      .value

  def compare(
      previous: Driver.Input,
      current: Driver.Input,
      budget: Int,
      all: Boolean
  ): IO[Response] =
    (
      open(previous.path, budget, Some(previous.text)),
      open(current.path, budget, Some(current.text))
    ).tupled.map:
      case (Left(failure), _) => failure
      case (_, Left(failure)) => failure
      case (Right(old), Right(fresh)) =>
        val result = FlowCompare(old.flow, fresh.flow, budget, all)
        response(result)

  def verify(
      path: String,
      formula: String,
      budget: Int,
      cases: Int,
      proof: Boolean,
      all: Boolean
  ): IO[Response] =
    val input = Driver.Input("property", formula)
    val checked =
      for
        file  <- EitherT(open(path, budget))
        query <- EitherT.fromEither[IO](Parser.temporal(formula).leftMap(input.failure))
        report <-
          Tlc.verify(file.flow, cases, budget, query, Option.when(proof)(file.digest), all).leftMap(
            input.failure
          )
      yield
        if proof && report.status == 0 then response(report) else property(report, formula, query)
    checked.merge

  def explore(
      path: String,
      budget: Int,
      proof: Boolean = false,
      cases: Option[Int] = Some(1),
      all: Boolean = false
  ): IO[Response] =
    open(path, budget).map:
      case Left(problem) => problem
      case Right(file) =>
        val result = Explore(file.flow, budget, Option.when(proof)(file.digest), cases, all)
        response(result)
