package vow.driver

import cats.effect.IO
import cats.effect.Resource

import java.nio.file.Files
import java.nio.file.Path
import scala.concurrent.duration.FiniteDuration

private[driver] object VerifierProcess:
  def find(name: String): IO[Option[Path]] =
    IO.blocking:
      sys.props.get(s"vow.$name") match
        case Some(binary) => Some(Path.of(binary))
        case None =>
          sys.env.get("PATH").iterator.flatMap(_.split(java.io.File.pathSeparator))
            .filter(_.nonEmpty).map(directory => Path.of(directory).resolve(name))
            .find(path => Files.isRegularFile(path) && Files.isExecutable(path)).map(
              _.toAbsolutePath
            )

  private def stop(process: Process): IO[Unit] =
    IO.blocking:
      if process.isAlive then
        val _ = process.destroyForcibly()
      val _ = process.waitFor()

  def run[A](builder: ProcessBuilder, timeout: FiniteDuration)(use: Process => A): IO[A] =
    Resource.make(IO.blocking(builder.start()))(stop).use: process =>
      // Interrupting the JVM thread alone cannot unblock a pipe read.
      IO.uncancelable: poll =>
        IO.blocking(use(process)).start.flatMap: worker =>
          poll(worker.joinWithNever).onCancel(stop(process) *> worker.join.void)
    .timeout(timeout)
