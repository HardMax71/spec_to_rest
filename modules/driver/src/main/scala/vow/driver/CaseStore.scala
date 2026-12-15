package vow.driver

import cats.effect.IO
import cats.effect.Resource
import cats.syntax.all.*

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

private[driver] object CaseStore:
  private def channel(path: Path, options: java.nio.file.OpenOption*): Resource[IO, FileChannel] =
    Resource.fromAutoCloseable(IO.blocking(FileChannel.open(path, options*)))

  private def write(path: Path, text: String): IO[Unit] =
    val parent = path.getParent
    val tmp = Resource.make(IO.blocking(Files.createTempFile(parent, ".vow-case-", ".part")))(p =>
      IO.blocking(Files.deleteIfExists(p)).void
    )
    tmp.use: file =>
      IO.blocking(Files.writeString(file, text)) *>
        channel(file, StandardOpenOption.WRITE).use(c => IO.blocking(c.force(true))) *>
        IO.blocking(Files.move(
          file,
          path,
          StandardCopyOption.ATOMIC_MOVE,
          StandardCopyOption.REPLACE_EXISTING
        )) *>
        channel(parent, StandardOpenOption.READ).use(c => IO.blocking(c.force(true)))

  def apply(source: String, store: String, budget: Int, command: CaseLog.Command): IO[Response] =
    FlowFile.open(source, budget).flatMap:
      case Left(response) => IO.pure(response)
      case Right(file) =>
        val path = Path.of(store).toAbsolutePath.normalize()
        val lock = path.resolveSibling(path.getFileName.toString + ".lock")
        val owner = channel(
          lock,
          StandardOpenOption.CREATE,
          StandardOpenOption.WRITE,
          LinkOption.NOFOLLOW_LINKS
        )
          .flatMap(ch => Resource.fromAutoCloseable(IO.blocking(ch.lock())))
        owner.use: _ =>
          IO.blocking:
            if Files.isSymbolicLink(path) then Left(CaseLog.invalid("Refusing a symbolic link."))
            else
              val saved = Option.unless(Files.notExists(path, LinkOption.NOFOLLOW_LINKS))(
                Files.readString(path)
              )
              for
                log     <- CaseLog.restore(file, saved, budget)
                updated <- log.perform(command, System.currentTimeMillis())
              yield (updated._1, updated._2, log.entries.size != updated._1.entries.size)
          .flatMap:
            case Left(error) => IO.pure(error)
            case Right((log, result, changed)) =>
              write(path, log.serialize).whenA(changed).as(log.show(result))
