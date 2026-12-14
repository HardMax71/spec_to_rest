package vowfox.cli

import cats.syntax.all.*
import io.circe.Json
import io.circe.JsonObject
import io.circe.parser.parse
import vowfox.testgen.ClauseManifest

import java.nio.file.Files
import java.nio.file.Path
import scala.jdk.CollectionConverters.*
import scala.util.Using

final case class CoverageOptions(
    report: Option[String] = None,
    required: List[String] = Nil,
    failOnGaps: Boolean = false
):
  def enabled: Boolean =
    report.nonEmpty || required.nonEmpty || failOnGaps

private[cli] object SampleCoverage:
  final case class Report(json: Json, gaps: List[String], missing: List[String], failed: Boolean)
  final private case class Row(id: String, status: String, data: Json)
  private type Outcomes = Map[String, Set[String]]

  private def events(lines: Iterator[String], tests: Set[String]): Either[String, Outcomes] =
    lines.foldLeft[Either[String, Outcomes]](Right(Map.empty)): (acc, line) =>
      acc.flatMap: prior =>
        line.split("\t", -1).toList match
          case List(name, status @ ("executed" | "filtered" | "failed")) if tests(name) =>
            Right(prior.updated(name, prior.getOrElse(name, Set.empty) + status))
          case _ => Left("invalid coverage event or test absent from this manifest")

  private def observe(data: JsonObject, seen: Outcomes): Either[String, Row] =
    val c = Json.fromJsonObject(data).hcursor
    for
      id         <- c.get[String]("id").leftMap(_.message)
      tests      <- c.get[List[String]]("tests").leftMap(_.message)
      generation <- c.get[String]("generation").leftMap(_.message)
      _ <- Either.cond(
             Set("generated", "unsupported", "outside_model")(generation) &&
               (tests.nonEmpty == (generation == "generated")),
             (),
             s"invalid generation state for $id"
           )
    yield
      val statuses = tests.flatMap(t => seen.getOrElse(t, Set.empty)).toSet
      val status = if generation != "generated" then generation
      else List("failed", "executed", "filtered").find(statuses).getOrElse("never_reached")
      val reason = status match
        case "never_reached" => Some("no sample reached this check")
        case "filtered"      => Some("all observed samples were discarded")
        case "failed"        => Some("the associated test failed, see the runner output")
        case _               => None
      val row = data.add("status", Json.fromString(status))
      Row(
        id,
        status,
        Json.fromJsonObject(reason.fold(row)(msg => row.add("reason", Json.fromString(msg))))
      )

  def reconcile(
      manifest: String,
      lines: Iterator[String],
      required: List[String]
  ): Either[String, Report] =
    for
      doc      <- parse(manifest).leftMap(_.message)
      c         = doc.hcursor
      version  <- c.get[Int]("version").leftMap(_.message)
      _        <- Either.cond(version == 1, (), s"unknown coverage manifest version $version")
      tests    <- c.get[List[String]]("tests").leftMap(_.message)
      outcomes <- events(lines, tests.toSet)
      clauses  <- c.get[List[JsonObject]]("clauses").leftMap(_.message)
      rows     <- clauses.traverse(observe(_, outcomes))
      _        <- Either.cond(rows.map(_.id).distinct.size == rows.size, (), "duplicate clause ID")
    yield
      val executed = rows.filter(_.status == "executed").map(_.id).toSet
      val gaps     = rows.filterNot(r => r.status == "outside_model" || executed(r.id)).map(_.id)
      val enriched = doc.mapObject(_.add("clauses", Json.fromValues(rows.map(_.data))))
      Report(
        enriched,
        gaps,
        required.distinct.filterNot(executed),
        rows.exists(_.status == "failed")
      )

  def run(
      root: Path,
      opts: CoverageOptions,
      log: Logger
  )(invoke: Option[Path] => ExitStatus): ExitStatus =
    if !opts.enabled then invoke(None)
    else
      val source = root.resolve(ClauseManifest.path)
      if !Files.isRegularFile(source) then
        log.error(s"missing $source, recompile the project with tests enabled")
        ExitStatus.Violations
      else
        val manifest = Files.readString(source)
        val file     = Files.createTempFile("vowfox-coverage-", ".events")
        try
          val rc = invoke(Some(file.toAbsolutePath))
          val result = Using.resource(Files.lines(file))(stream =>
            reconcile(manifest, stream.iterator().asScala, opts.required)
          )
          result match
            case Left(msg) =>
              log.error(s"could not reconcile sampled coverage: $msg")
              if rc == ExitStatus.Ok then ExitStatus.Violations else rc
            case Right(report) =>
              opts.report.foreach: dest =>
                val target = Path.of(dest).toAbsolutePath
                val _      = Files.createDirectories(target.getParent)
                val _      = Files.writeString(target, report.json.spaces2 + "\n")
              val blocked =
                if opts.failOnGaps then (report.gaps ++ report.missing).distinct else report.missing
              log.info(s"sampled behavioral coverage: ${report.gaps.size} gaps")
              if blocked.nonEmpty then
                log.error("uncovered required clauses: " + blocked.mkString(", "))
              if rc != ExitStatus.Ok then rc
              else if blocked.nonEmpty || report.failed then ExitStatus.Violations
              else ExitStatus.Ok
        finally
          val _ = Files.deleteIfExists(file)
