package vow.driver

import cats.effect.IO
import cats.syntax.all.*
import vow.Explore
import vow.Flow
import vow.syntax.Parser

import java.nio.file.Files
import java.nio.file.Path

final private[driver] case class FlowFile(flow: Flow, digest: String)

private[driver] object FlowFile:
  def open(path: String, budget: Int): IO[Either[Response, FlowFile]] =
    IO.blocking:
      val file   = Path.of(path)
      val root   = file.toAbsolutePath.getParent.toRealPath()
      val source = Driver.Input(path, Files.readString(file))
      for
        spec <- Parser.network(source.text).leftMap(source.failure)
        _ <- Either.cond(
               spec.actors.size <= budget,
               (),
               Response(3, "V403 Too many participants for this budget.")
             )
        pairs <- spec.actors.traverse: participant =>
                   val id    = participant.actor.text
                   val local = root.resolve(id + ".vow")
                   if Files.isSymbolicLink(local) || !Files.isRegularFile(local) then
                     Left(source.failure(List(participant.actor.error(
                       "V401",
                       s"Expected a local file $id.vow beside this flow."
                     ))))
                   else
                     val workspace = Workspace.open(local.toString)
                     workspace.checked(budget).flatMap: checked =>
                       Either.cond(
                         checked.proved,
                         id -> checked,
                         workspace.failure(checked.unresolved)
                       )
        linked <- Flow.link(spec, pairs.toMap).leftMap(source.failure)
        pins    = pairs.map((id, checked) => id + " " + checked.plan.digest)
      yield FlowFile(linked, Parser.digest((Parser.digest(source.text) :: pins).mkString("\n")))

  def explore(path: String, budget: Int, proof: Boolean = false): IO[Response] =
    open(path, budget).map:
      case Left(problem) => problem
      case Right(file) if proof && file.flow.open.nonEmpty =>
        Response(
          3,
          "V408 Cannot certify sampled inputs. Replace accept with a closed set of offers."
        )
      case Right(file) =>
        val result = Explore(file.flow, budget, Option.when(proof)(file.digest))
        Response(result.status, result.text)
