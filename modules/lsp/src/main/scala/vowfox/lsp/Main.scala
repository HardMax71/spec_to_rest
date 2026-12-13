package vowfox.lsp

import cats.effect.Deferred
import cats.effect.ExitCode
import cats.effect.IO
import cats.effect.IOApp
import cats.effect.Ref
import cats.effect.Resource
import cats.effect.std.Dispatcher
import cats.syntax.apply.*
import org.eclipse.lsp4j.launch.LSPLauncher
import org.eclipse.lsp4j.services.LanguageClient

import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.Executors
import java.util.function.Function

object Main extends IOApp:
  def run(args: List[String]): IO[ExitCode] =
    serve(System.in, System.out)

  private[lsp] def serve(input: InputStream, output: OutputStream): IO[ExitCode] =
    val pool = Resource.make(IO(Executors.newCachedThreadPool(r =>
      val thread = new Thread(r, "vowfox-rpc")
      thread.setDaemon(true)
      thread
    )))(p => IO(p.shutdownNow()).void)
    (Dispatcher.sequential[IO], pool).tupled.use: (dispatcher, threads) =>
      for
        state    <- Ref.of[IO, Workspace](Workspace())
        stopping <- Ref.of[IO, Boolean](false)
        exited   <- Deferred[IO, ExitCode]
        client   <- Deferred[IO, LanguageClient]
        server = new Server(
                   dispatcher,
                   state,
                   stopping,
                   exited,
                   params =>
                     client.get.flatMap(c => IO.blocking(c.publishDiagnostics(params)))
                 )
        launcher <-
          IO(LSPLauncher.createServerLauncher(server, input, output, threads, Function.identity()))
        _        <- client.complete(launcher.getRemoteProxy)
        listener <- IO(launcher.startListening())
        result <- IO.race(exited.get, IO.interruptible(listener.get()).void).map(_.fold(
                    identity,
                    _ => ExitCode.Success
                  ))
      yield result
