package vowfox.lsp

import cats.effect.Deferred
import cats.effect.ExitCode
import cats.effect.IO
import cats.effect.Ref
import cats.effect.std.Dispatcher
import cats.syntax.foldable.*
import org.eclipse.lsp4j.CompletionItem
import org.eclipse.lsp4j.CompletionList
import org.eclipse.lsp4j.CompletionOptions
import org.eclipse.lsp4j.CompletionParams
import org.eclipse.lsp4j.DefinitionParams
import org.eclipse.lsp4j.DidChangeConfigurationParams
import org.eclipse.lsp4j.DidChangeTextDocumentParams
import org.eclipse.lsp4j.DidChangeWatchedFilesParams
import org.eclipse.lsp4j.DidCloseTextDocumentParams
import org.eclipse.lsp4j.DidOpenTextDocumentParams
import org.eclipse.lsp4j.DidSaveTextDocumentParams
import org.eclipse.lsp4j.Hover
import org.eclipse.lsp4j.HoverParams
import org.eclipse.lsp4j.InitializeParams
import org.eclipse.lsp4j.InitializeResult
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.LocationLink
import org.eclipse.lsp4j.MarkupContent
import org.eclipse.lsp4j.PublishDiagnosticsParams
import org.eclipse.lsp4j.ServerCapabilities
import org.eclipse.lsp4j.TextDocumentPositionParams
import org.eclipse.lsp4j.TextDocumentSyncKind
import org.eclipse.lsp4j.jsonrpc.messages.Either as Choice
import org.eclipse.lsp4j.services.LanguageServer
import org.eclipse.lsp4j.services.TextDocumentService
import org.eclipse.lsp4j.services.WorkspaceService

import java.util.List as JList
import java.util.concurrent.CompletableFuture
import scala.jdk.CollectionConverters.*

final private[lsp] class Server(
    dispatcher: Dispatcher[IO],
    state: Ref[IO, Workspace],
    shutdownRequested: Ref[IO, Boolean],
    exited: Deferred[IO, ExitCode],
    publish: PublishDiagnosticsParams => IO[Unit]
) extends LanguageServer:
  // Both edits and requests enter the same sequential dispatcher so requests
  // always see the last preceding change, even while an import is being read.
  private def request[A](action: IO[A]): CompletableFuture[A] =
    val answer = new CompletableFuture[A]()
    dispatcher.unsafeRunAndForget(action.attempt.flatMap:
      case Left(e)      => IO(answer.completeExceptionally(e)).void
      case Right(value) => IO(answer.complete(value)).void
    )
    answer

  override def initialize(params: InitializeParams): CompletableFuture[InitializeResult] =
    request(IO.delay:
      val caps = new ServerCapabilities()
      caps.setTextDocumentSync(TextDocumentSyncKind.Full)
      caps.setCompletionProvider(new CompletionOptions())
      caps.setDefinitionProvider(true)
      caps.setHoverProvider(true)
      new InitializeResult(caps)
    )

  override def shutdown(): CompletableFuture[Object] =
    // JSON-RPC requires an explicit null result for a successful shutdown.
    request(shutdownRequested.set(true)).thenAccept(_ => ()).thenApply[Object](identity)

  override def exit(): Unit =
    dispatcher.unsafeRunAndForget(shutdownRequested.get.flatMap: clean =>
      exited.complete(if clean then ExitCode.Success else ExitCode.Error).void)

  private def update(change: Workspace => IO[(Workspace, List[PublishDiagnosticsParams])]): Unit =
    dispatcher.unsafeRunAndForget(state.get.flatMap(change).flatMap: (next, notifications) =>
      state.set(next) *> notifications.traverse_(publish))

  private def refresh(): Unit =
    update(w => w.refresh(w.buffers))

  private def query[A](params: TextDocumentPositionParams)(f: Index => A): CompletableFuture[A] =
    request(state.get.map(w => f(w.indexes.getOrElse(params.getTextDocument.getUri, Index.empty))))

  private val documents = new TextDocumentService:
    override def didOpen(params: DidOpenTextDocumentParams): Unit =
      val doc = params.getTextDocument
      update(_.edit(doc.getUri, Some(Buffer(doc.getUri, doc.getText, doc.getVersion))))

    override def didChange(params: DidChangeTextDocumentParams): Unit =
      val doc = params.getTextDocument
      params.getContentChanges.asScala.lastOption.filter(e => Option(e.getRange).isEmpty).foreach:
        change =>
          update(_.edit(doc.getUri, Some(Buffer(doc.getUri, change.getText, doc.getVersion))))

    override def didClose(params: DidCloseTextDocumentParams): Unit =
      update(_.edit(params.getTextDocument.getUri, None))

    override def didSave(params: DidSaveTextDocumentParams): Unit =
      refresh()

    override def completion(params: CompletionParams)
        : CompletableFuture[Choice[JList[CompletionItem], CompletionList]] =
      query(params): index =>
        val items = index.visible(params.getPosition).distinctBy(_.name).sortBy(_.name).map: d =>
          val item = new CompletionItem(d.name)
          item.setDetail(d.detail)
          item
        Choice.forLeft(items.asJava)

    override def definition(params: DefinitionParams)
        : CompletableFuture[Choice[JList[? <: Location], JList[? <: LocationLink]]] =
      query(params): index =>
        Choice.forLeft(index.resolve(params.getPosition).map(_._2.target).toList.asJava)

    // The LSP4J boundary requires a JSON null to dismiss an unresolved hover.
    @SuppressWarnings(Array("org.wartremover.warts.Null"))
    override def hover(params: HoverParams): CompletableFuture[Hover | Null] =
      query(params): index =>
        val result = index.resolve(params.getPosition).map: (ref, decl) =>
          new Hover(new MarkupContent("plaintext", decl.detail), ref.range)
        result.orNull[Hover | Null]

  private val workspace = new WorkspaceService:
    override def didChangeConfiguration(params: DidChangeConfigurationParams): Unit =
      ()

    override def didChangeWatchedFiles(params: DidChangeWatchedFilesParams): Unit =
      refresh()

  override def getTextDocumentService(): TextDocumentService =
    documents

  override def getWorkspaceService(): WorkspaceService =
    workspace
