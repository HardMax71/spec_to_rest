package vowfox.lsp

import cats.effect.IO
import cats.syntax.traverse.*
import org.eclipse.lsp4j.Diagnostic
import org.eclipse.lsp4j.DiagnosticSeverity
import org.eclipse.lsp4j.PublishDiagnosticsParams
import vowfox.lint.LintDiagnostic
import vowfox.lint.LintLevel
import vowfox.lint.Validation
import vowfox.parser.SpecLoader

import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import scala.collection.mutable
import scala.jdk.CollectionConverters.*
import scala.util.Try

final private[lsp] case class Buffer(uri: String, text: String, version: Int)

final private[lsp] case class Workspace(
    buffers: Map[Path, Buffer] = Map.empty,
    indexes: Map[String, Index] = Map.empty,
    reported: Set[String] = Set.empty
):
  private def inspect(
      root: Path,
      open: Map[Path, Buffer]
  ): IO[(Index, List[(String, Diagnostic)])] =
    def uri(path: Path): String =
      open.get(path).fold(path.toUri.toString)(_.uri)
    val sources = mutable.Map.empty[Path, Source]
    val units   = List.newBuilder[Index]
    val inputs  = open.map((path, b) => path -> b.text)
    SpecLoader.inspect(root, inputs, !sys.env.contains("VOWFOX_SINGLE_FILE")) {
      (path, text, parsed) =>
        val source = new Source(text)
        sources.update(path, source)
        units += Index.build(source, uri(path), parsed.tree, path.equals(root))
        ()
    }.map: result =>
      val issues = result.value match
        case Left(errors) =>
          errors.map(e => LintDiagnostic(e.code, LintLevel.Error, e.message, e.span))
        case Right(ir) => Validation.check(ir).fold(identity, _._2)
      val diagnostics = issues.map: issue =>
        val path  = issue.span.flatMap(result.files.fileFor).map(p => Path.of(p)).getOrElse(root)
        val range = sources.getOrElse(path, new Source("")).range(issue.span)
        val level = if issue.level == LintLevel.Error then DiagnosticSeverity.Error
        else DiagnosticSeverity.Warning
        uri(path) -> new Diagnostic(range, issue.message, level, "vowfox", issue.code)
      val all = units.result()
      Index(all.flatMap(_.symbols), all.flatMap(_.uses)) -> diagnostics

  // Rebuild every open entry point, including importers of an edited library.
  // Emit the union once per URI, clearing diagnostics from old dependency graphs.
  def refresh(open: Map[Path, Buffer]): IO[(Workspace, List[PublishDiagnosticsParams])] =
    open.keys.toList.sortBy(_.toString).traverse: path =>
      inspect(path, open).map(open(path).uri -> _)
    .map: results =>
      val issues  = results.flatMap(_._2._2).groupMap(_._1)(_._2)
      val byUri   = open.values.map(b => b.uri -> b).toMap
      val current = byUri.keySet ++ issues.keySet
      val notifications = (reported ++ current).toList.sorted.map: uri =>
        val entries = issues.getOrElse(uri, Nil).distinct
        val params  = new PublishDiagnosticsParams(uri, entries.asJava)
        byUri.get(uri).foreach(b => params.setVersion(b.version))
        params
      val indexes = results.map((uri, pair) => uri -> pair._1).toMap
      Workspace(open, indexes, current) -> notifications

  def edit(uri: String, buffer: Option[Buffer]): IO[(Workspace, List[PublishDiagnosticsParams])] =
    IO.blocking:
      Try {
        val raw = Path.of(URI.create(uri))
        if Files.exists(raw) then raw.toRealPath() else raw.toAbsolutePath.normalize()
      }.toOption
    .flatMap:
      case None => IO.pure(this -> Nil)
      case Some(path) =>
        val stale = buffer.exists(next => buffers.get(path).exists(_.version >= next.version))
        if stale then IO.pure(this -> Nil)
        else refresh(buffers.updatedWith(path)(_ => buffer))
