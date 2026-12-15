package vow.driver

import cats.effect.IO
import cats.effect.Resource
import cats.syntax.all.*
import vow.syntax.Parser

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

private[driver] object CaseStore:
  private def channel(path: Path, options: java.nio.file.OpenOption*): Resource[IO, FileChannel] =
    Resource.fromAutoCloseable(IO.blocking(FileChannel.open(path, options*)))

  private def write(path: Path, text: String, fresh: Boolean = false): IO[Unit] =
    val parent = path.getParent
    val tmp = Resource.make(IO.blocking(Files.createTempFile(parent, ".vow-case-", ".part")))(p =>
      IO.blocking(Files.deleteIfExists(p)).void
    )
    tmp.use: file =>
      IO.blocking(Files.writeString(file, text)) *>
        channel(file, StandardOpenOption.WRITE).use(c => IO.blocking(c.force(true))) *>
        IO.blocking {
          if fresh then Files.createLink(path, file)
          else
            Files.move(
              file,
              path,
              StandardCopyOption.ATOMIC_MOVE,
              StandardCopyOption.REPLACE_EXISTING
            )
        } *>
        channel(parent, StandardOpenOption.READ).use(c => IO.blocking(c.force(true)))

  private def exclusive(path: Path): Resource[IO, java.nio.channels.FileLock] =
    val lock = path.resolveSibling(path.getFileName.toString + ".lock")
    channel(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)
      .flatMap(ch => Resource.fromAutoCloseable(IO.blocking(ch.lock())))

  def upgrade(old: String, next: String, store: String, output: String, budget: Int): IO[Response] =
    (FlowFile.open(old, budget), FlowFile.open(next, budget)).tupled.flatMap:
      case (Left(failure), _) => IO.pure(failure)
      case (_, Left(failure)) => IO.pure(failure)
      case (Right(original), Right(target)) =>
        val input = Path.of(store).toAbsolutePath.normalize()
        val dest  = Path.of(output).toAbsolutePath.normalize()
        List(input, dest).distinct.sortBy(_.toString).traverse(exclusive).use: _ =>
          IO.blocking:
            if Files.exists(dest, LinkOption.NOFOLLOW_LINKS) ||
              !Files.isRegularFile(input, LinkOption.NOFOLLOW_LINKS)
            then
              Left(CaseLog.invalid("Use a regular input and a new output file."))
            else
              Pool.upgrade(original, target, Files.readString(input), budget, output)
          .flatMap:
            case Left(error)             => IO.pure(error)
            case Right((text, response)) => write(dest, text, true).as(response)

  def apply(
      source: String,
      store: String,
      budget: Int,
      command: CaseLog.Command,
      id: Option[String],
      proposal: Option[String]
  ): IO[Response] =
    FlowFile.open(source, budget).flatMap:
      case Left(response) => IO.pure(response)
      case Right(file) =>
        val path = Path.of(store).toAbsolutePath.normalize()
        exclusive(path).use: _ =>
          IO.blocking:
            val exists = !Files.notExists(path, LinkOption.NOFOLLOW_LINKS)
            if exists && !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) then
              Left(CaseLog.invalid(
                "Use a regular case file. Refusing a symbolic link or special file."
              ))
            else
              val saved = Option.when(exists)(Files.readString(path))
              Pool.perform(file, saved, budget, id, command, System.currentTimeMillis()).map(
                saved -> _
              )
          .flatMap:
            case Left(error) => IO.pure(error)
            case Right((saved, update)) =>
              (update.next, proposal) match
                case (None, _)          => IO.pure(update.response)
                case (Some(text), None) => write(path, text).as(update.response)
                case (Some(text), Some(out)) =>
                  val dest    = Path.of(out).toAbsolutePath.normalize()
                  val prior   = saved.fold("absent")(Parser.digest)
                  val summary = s"PROPOSAL $prior ${Parser.digest(text)}\n${update.response.text}"
                  if path.equals(dest) || Files.exists(dest, LinkOption.NOFOLLOW_LINKS) then
                    IO.pure(CaseLog.invalid("Use a fresh proposal path."))
                  else write(dest, text, true).as(Response(0, summary))
