package vowfox.cli

import cats.effect.IO
import cats.syntax.traverse.*
import io.circe.Json
import vowfox.synth.DafnyCli
import vowfox.synth.DafnyVerifier
import vowfox.synth.HintDiscovery

import java.nio.file.Files
import java.nio.file.Path

private[cli] object DiscoverHints:
  private def inspect(
      directory: String,
      verifier: DafnyVerifier,
      timeout: Int
  ): IO[Either[(ExitStatus, String), Option[HintDiscovery.Evidence]]] =
    val pair = IO.blocking:
      val root = Path.of(directory)
      (Files.readString(root.resolve("failed.dfy")), Files.readString(root.resolve("verified.dfy")))
    pair.attempt.flatMap:
      case Left(_) =>
        IO.pure(Left(ExitStatus.Violations -> "expected readable failed.dfy and verified.dfy"))
      case Right((before, after)) => HintDiscovery.replay(before, after, verifier, timeout).map(
          _.left.map(ExitStatus.Backend -> _)
        )

  def run(
      histories: List[String],
      binary: Option[String],
      timeout: Int,
      log: Logger
  ): IO[ExitStatus] =
    DafnyCli.resolveBinary(binary).flatMap:
      case Left(message) => IO.delay(log.error(message)).as(ExitStatus.Backend)
      case Right(dafny) => DafnyCli.make(dafny).use: verifier =>
          histories.traverse(inspect(_, verifier, timeout)).flatMap: results =>
            val errors = results.zipWithIndex.collect { case (Left((code, reason)), idx) =>
              code -> s"history ${idx + 1}: $reason"
            }
            if errors.nonEmpty then
              val code = if errors.exists(_._1 == ExitStatus.Backend) then ExitStatus.Backend
              else ExitStatus.Violations
              IO.delay(errors.foreach(e => log.error(e._2))).as(code)
            else
              val accepted   = results.collect { case Right(Some(evidence)) => evidence }
              val candidates = HintDiscovery.group(accepted)
              val report = Json.obj(
                "pairs"      -> Json.fromInt(results.length),
                "excluded"   -> Json.fromInt(results.size - accepted.size),
                "candidates" -> Json.fromValues(candidates.map(_.json))
              )
              IO.delay(log.data(report.spaces2)).as(ExitStatus.Ok)
