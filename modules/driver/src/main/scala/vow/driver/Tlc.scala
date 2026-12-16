package vow.driver

import cats.data.EitherT
import cats.effect.IO
import cats.effect.Resource
import vow.Explore.Report
import vow.Flow
import vow.Problem
import vow.Source
import vow.Temporal
import vow.Tla

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import scala.util.Using

private[driver] object Tlc:
  private val scratch = Resource.make(IO.blocking(Files.createTempDirectory("vow-tlc-"))): folder =>
    IO.blocking:
      Using.resource(Files.walk(folder)): paths =>
        paths.iterator().asScala.toList.reverse.foreach(Files.delete(_))

  def verify(
      flow: Flow,
      cases: Int,
      budget: Int,
      query: Source.Formula,
      digest: Option[String],
      all: Boolean
  ): EitherT[IO, List[Problem], Report] =
    for
      binary <- EitherT.liftF[IO, List[Problem], Option[Path]](VerifierProcess.find("tlc"))
      result <-
        EitherT.fromEither[IO](Temporal(flow, cases, budget, query, digest, all, binary.nonEmpty))
      verified <- EitherT.liftF[IO, List[Problem], Report]:
                    result match
                      case local: Report => IO.pure(local)
                      case job: Tla.Job => binary match
                          case Some(path) =>
                            check(path, job.model).map:
                              case Left(detail) =>
                                Report(3, s"V403  TLC could not finish this check.\n\n$detail")
                              case Right(holds) => job.confirm(holds)
                          case None => IO(job.reference())
    yield verified

  private[driver] def check(binary: Path, model: Tla.Model): IO[Either[String, Boolean]] =
    scratch.use: folder =>
      IO.blocking:
        val _ = Files.writeString(folder.resolve("Vow.tla"), model.source)
        val _ = Files.writeString(folder.resolve("Vow.cfg"), model.config)
        val command = new ProcessBuilder(binary.toString, "-tool", "-workers", "1", "Vow")
          .directory(folder.toFile).redirectErrorStream(true)
        // The second jpackage launcher must initialize its own JVM arguments.
        val _ = command.environment().remove("_JPACKAGE_LAUNCHER")
        command
      .flatMap: command =>
        VerifierProcess.run(command, 45.seconds): process =>
          val codes = Using.resource(process.inputReader(StandardCharsets.UTF_8)): reader =>
            reader.lines().iterator().asScala.flatMap: line =>
              line.stripPrefix("@!@!@STARTMSG ").takeWhile(_.isDigit).toIntOption.filter(_ =>
                line.startsWith("@!@!@STARTMSG ")
              )
            .toSet
          verdict(model, process.waitFor(), codes)
    .handleError:
      case _: java.util.concurrent.TimeoutException =>
        Left("TLC exceeded the time limit. Reduce the case count or simplify the flow.")
      case _ => Left("Check the TLC installation and the temporary directory.")

  private[driver] def verdict(
      model: Tla.Model,
      exit: Int,
      codes: Set[Int]
  ): Either[String, Boolean] =
    // TLC's -tool message codes are defined in tlc2.output.EC. A zero exit alone
    // also occurs for commands that never checked a model.
    val safety   = codes(2107) || codes(2110)
    val liveness = codes(2116)
    val result = exit match
      case 0 if codes(2193) && !safety && !liveness => Some(true)
      case 12 if model.invariant && safety && !liveness && !codes(2193) =>
        Some(false)
      case 13 if !model.invariant && liveness && !safety && !codes(2193) =>
        Some(false)
      case _ => None
    result.filter(_ => codes(2186)).map(model.interpret)
      .toRight(s"Unexpected TLC response (exit $exit). Check the TLC version and model limits.")
