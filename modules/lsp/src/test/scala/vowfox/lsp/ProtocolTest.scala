package vowfox.lsp

import cats.effect.ExitCode
import cats.effect.IO
import cats.effect.Resource
import munit.CatsEffectSuite
import org.eclipse.lsp4j.ClientCapabilities
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializedParams
import org.eclipse.lsp4j.MessageActionItem
import org.eclipse.lsp4j.MessageParams
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ShowMessageRequestParams
import org.eclipse.lsp4j.TextDocumentContentChangeEvent
import org.eclipse.lsp4j.TextDocumentIdentifier
import org.eclipse.lsp4j.TextDocumentItem
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier
import org.eclipse.lsp4j.launch.LSPLauncher
import org.eclipse.lsp4j.services.LanguageClient
import org.eclipse.lsp4j.services.LanguageServer

import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.function.Function
import scala.jdk.CollectionConverters.*

class ProtocolTest extends CatsEffectSuite:
  final private class Editor extends LanguageClient:
    private val messages = new LinkedBlockingQueue[PublishDiagnosticsParams]()
    def receive: IO[PublishDiagnosticsParams] =
      IO.blocking(Option(messages.poll(15, TimeUnit.SECONDS)).getOrElse(fail("no diagnostics")))

    override def publishDiagnostics(params: PublishDiagnosticsParams): Unit =
      messages.put(params)

    override def telemetryEvent(event: Object): Unit =
      ()

    override def showMessage(params: MessageParams): Unit =
      fail(params.getMessage)

    override def showMessageRequest(params: ShowMessageRequestParams)
        : CompletableFuture[MessageActionItem] =
      fail(params.getMessage)

    override def logMessage(params: MessageParams): Unit =
      ()

  private val pipe =
    for
      read  <- Resource.fromAutoCloseable(IO(new PipedInputStream(65536)))
      write <- Resource.fromAutoCloseable(IO(new PipedOutputStream(read)))
    yield (read, write)

  private def connect(editor: Editor): Resource[IO, (LanguageServer, IO[ExitCode])] =
    for
      in      <- pipe
      out     <- pipe
      pool    <- Resource.make(IO(Executors.newCachedThreadPool()))(p => IO(p.shutdownNow()).void)
      service <- Main.serve(in._1, out._2).background
      launcher <- Resource.eval(IO(LSPLauncher.createClientLauncher(
                    editor,
                    out._1,
                    in._2,
                    pool,
                    Function.identity()
                  )))
      _ <- Resource.eval(IO(launcher.startListening()))
    yield launcher.getRemoteProxy -> service.flatMap(_.embedNever)

  private val shared = "service Common { type CopyId = Int }"
  private val spec =
    """import "shared.spec"
      |service Library {
      |  operation Next {
      |    input: id: CopyId
      |    output: nextId: Int
      |    requires: id > 0
      |    ensures: nextId = id + 1
      |  }
      |}""".stripMargin

  test("stdio protocol handles import navigation, incomplete edits, semantic errors and close"):
    val editor = new Editor()
    val directory = Resource.make(IO.blocking(Files.createTempDirectory("editor")))(dir =>
      IO.blocking {
        val _ = Files.deleteIfExists(dir.resolve("shared.spec"))
        Files.delete(dir)
      }
    )
    directory.use: dir =>
      val uri   = dir.resolve("main.spec").toUri.toString
      val doc   = new TextDocumentIdentifier(uri)
      val point = new Position(3, 16)
      val init  = new InitializeParams()
      init.setCapabilities(new ClientCapabilities())
      connect(editor).use: (server, exit) =>
        val files = server.getTextDocumentService
        def edit(version: Int, text: String): IO[PublishDiagnosticsParams] =
          val params = new DidChangeTextDocumentParams(
            new VersionedTextDocumentIdentifier(uri, version),
            java.util.List.of(new TextDocumentContentChangeEvent(text))
          )
          IO(files.didChange(params)) *> editor.receive
        for
          lib <- IO.blocking(Files.writeString(dir.resolve("shared.spec"), shared))
          _   <- IO.fromCompletableFuture(IO(server.initialize(init)))
          _   <- IO(server.initialized(new InitializedParams()))
          _ <- IO(files.didOpen(new DidOpenTextDocumentParams(new TextDocumentItem(
                 uri,
                 "spec",
                 1,
                 spec
               ))))
          opened <- editor.receive
          _       = assertEquals(opened.getDiagnostics.size, 0)
          hover  <- IO.fromCompletableFuture(IO(files.hover(new HoverParams(doc, point))))
          _       = assert(hover.getContents.getRight.getValue.contains("type CopyId"))
          definition <-
            IO.fromCompletableFuture(IO(files.definition(new DefinitionParams(doc, point))))
          target = definition.getLeft.get(0)
          _      = assertEquals(target.getUri, lib.toRealPath().toUri.toString)
          _      = assertEquals(target.getRange.getStart.getCharacter, shared.indexOf("CopyId"))
          completions <-
            IO.fromCompletableFuture(IO(files.completion(new CompletionParams(doc, point))))
          _           = assert(completions.getLeft.asScala.exists(_.getLabel == "CopyId"))
          incomplete <- edit(2, spec.dropRight(3))
          _           = assertEquals(incomplete.getDiagnostics.get(0).getCode.getLeft, "parse")
          recovery <-
            IO.fromCompletableFuture(IO(files.definition(new DefinitionParams(doc, point))))
          _          = assertEquals(recovery.getLeft.get(0).getUri, target.getUri)
          semantic  <- edit(3, spec.replace("id + 1", "missing + 1"))
          error      = semantic.getDiagnostics.get(0)
          _          = assertEquals(error.getRange.getStart.getCharacter, 22)
          _          = assert(error.getMessage.getLeft.contains("missing"))
          corrected <- edit(4, spec)
          _          = assertEquals(corrected.getDiagnostics.size, 0)
          _         <- edit(5, "service")
          _         <- IO(files.didClose(new DidCloseTextDocumentParams(doc)))
          cleared   <- editor.receive
          _          = assertEquals(cleared.getDiagnostics.size, 0)
          _         <- IO.fromCompletableFuture(IO(server.shutdown()))
          _         <- IO(server.exit())
          _         <- exit.assertEquals(ExitCode.Success)
        yield ()

  test("unsaved library updates refresh importers and obsolete document versions are ignored"):
    val root = java.nio.file.Path.of("editor-example").toAbsolutePath
    val uri  = root.resolve("main.spec").toUri.toString
    val lib  = root.resolve("shared.spec").toUri.toString
    for
      invalid <- Workspace().edit(uri, Some(Buffer(uri, spec, 1)))
      _ = assert(invalid._2.flatMap(_.getDiagnostics.asScala).exists(
            _.getMessage.getLeft.contains("File not found")
          ))
      valid  <- invalid._1.edit(lib, Some(Buffer(lib, shared, 2)))
      _       = assert(valid._2.forall(_.getDiagnostics.isEmpty))
      _       = assert(valid._1.indexes(uri).resolve(new Position(3, 16)).isDefined)
      stale  <- valid._1.edit(lib, Some(Buffer(lib, "service", 1)))
      _       = assert(stale._2.isEmpty)
      broken <- stale._1.edit(lib, Some(Buffer(lib, "service", 3)))
      _       = assert(broken._2.exists(p => p.getUri == lib && !p.getDiagnostics.isEmpty))
      _       = assert(broken._1.indexes(uri).resolve(new Position(3, 16)).isEmpty)
      closed <- broken._1.edit(lib, None)
    yield
      assert(closed._2.exists(p => p.getUri == lib && p.getDiagnostics.isEmpty))
      assert(closed._2.exists(p => p.getUri == uri && !p.getDiagnostics.isEmpty))

  test("navigation respects parameter scope and UTF-16 offsets after a non-BMP character"):
    val uri = java.nio.file.Path.of("scope.spec").toAbsolutePath.toUri.toString
    val code =
      """service Example {
        |  operation First { input: value: Int ensures: value > 0 }
        |  operation Second { input: value: Int ensures: /* 📚 */ value > 0 }
        |}""".stripMargin
    val row = code.linesIterator.drop(2).next()
    val at  = new Position(2, row.lastIndexOf("value"))
    Workspace().edit(uri, Some(Buffer(uri, code, 1))).map: (workspace, _) =>
      val resolved = workspace.indexes(uri).resolve(at).getOrElse(fail("unresolved parameter"))
      val range    = resolved._2.target.getRange
      assertEquals(range.getStart.getLine, 2)
      assertEquals(range.getStart.getCharacter, row.indexOf("value"))
      assertEquals(resolved._1.range.getEnd.getCharacter, at.getCharacter + 5)
