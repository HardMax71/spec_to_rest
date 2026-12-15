package vow.driver

import cats.effect.IO
import cats.syntax.all.*
import vow.Explore
import vow.Flow
import vow.FlowCompare
import vow.Temporal
import vow.syntax.Parser

import java.nio.file.Files
import java.nio.file.Path

final private[driver] case class FlowFile(flow: Flow, digest: String):
  def completion(budget: Int, proof: Boolean = false): Response =
    val result = Explore(flow, budget, Option.when(proof)(digest), None, all = true)
    Response(result.status, result.text)

private[driver] object FlowFile:
  def open(
      path: String,
      budget: Int,
      buffer: Option[String] = None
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
               Response(3, "V403 Too many participants for this budget.")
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
                     val workspace = Workspace.open(local.toString)
                     workspace.checked(budget).flatMap: checked =>
                       workspace.resolved.flatMap: linked =>
                         Either.cond(
                           checked.proved,
                           id -> (checked, linked.fingerprint),
                           workspace.failure(checked.unresolved)
                         )
        modules = files.toMap
        pairs   = spec.actors.map(p => p.actor.text -> modules(p.file.text)._1)
        linked <-
          Flow.link(spec, pairs.toMap, modules.view.mapValues(_._2).toMap).leftMap(source.failure)
        pins = pairs.map((id, checked) => id + " " + checked.plan.digest)
      yield FlowFile(linked, Parser.digest((Parser.digest(source.text) :: pins).mkString("\n")))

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
        Response(result.status, result.text)

  def verify(
      path: String,
      formula: String,
      budget: Int,
      cases: Int,
      proof: Boolean,
      all: Boolean
  ): IO[Response] =
    val input = Driver.Input("property", formula)
    open(path, budget).map:
      case Left(problem) => problem
      case Right(file) =>
        Parser.temporal(formula).flatMap(Temporal(
          file.flow,
          cases,
          budget,
          _,
          Option.when(proof)(file.digest),
          all
        ))
          .fold(input.failure, result => Response(result.status, result.text))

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
        Response(result.status, result.text)
