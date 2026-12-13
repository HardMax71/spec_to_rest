package vowfox.verify

import io.circe.Json
import io.circe.Printer
import vowfox.ir.SourceFiles
import vowfox.ir.generated.VowfoxGenerated.*

object JsonReport:

  val SchemaVersion: Int = 3

  private val printer: Printer = Printer.spaces2.copy(dropNullValues = false)

  def toJson(
      specFile: String,
      report: ConsistencyReport,
      totalMs: Double,
      files: SourceFiles = SourceFiles.empty
  ): Json =
    reportJson(specFile, report.outcome, report.complete, totalMs, report.checks)(using files)

  def invalidInput(specFile: String): Json =
    reportJson(specFile, VerificationOutcome.Violation, false, 0.0, Nil)(using SourceFiles.empty)

  private def reportJson(
      specFile: String,
      outcome: VerificationOutcome,
      complete: Boolean,
      totalMs: Double,
      checks: List[CheckResult]
  )(using SourceFiles): Json =
    Json.obj(
      "schemaVersion" -> Json.fromInt(SchemaVersion),
      "specFile"      -> Json.fromString(specFile),
      "ok"            -> Json.fromBoolean(outcome == VerificationOutcome.Passed),
      "complete"      -> Json.fromBoolean(complete),
      "outcome"       -> Json.fromString(outcome.token),
      "totalMs"       -> Json.fromDoubleOrNull(totalMs),
      "checks"        -> Json.arr(checks.map(checkJson)*)
    )

  def render(json: Json): String =
    printer.print(json) + "\n"

  private def checkJson(c: CheckResult)(using SourceFiles): Json =
    Json.obj(
      "id"            -> Json.fromString(c.id),
      "kind"          -> Json.fromString(CheckKind.token(c.kind)),
      "tool"          -> Json.fromString(VerifierTool.token(c.tool)),
      "trust"         -> Json.fromString(TrustLevel.token(c.trust)),
      "operationName" -> optString(c.operationName),
      "invariantName" -> optString(c.invariantName),
      "status"        -> Json.fromString(CheckOutcome.token(c.status)),
      "durationMs"    -> Json.fromDoubleOrNull(c.durationMs),
      "detail"        -> optString(c.detail),
      "sourceSpans"   -> Json.arr(c.sourceSpans.map(spanJson)*),
      "diagnostic"    -> c.diagnostic.fold(Json.Null)(diagnosticJson)
    )

  private def diagnosticJson(d: VerificationDiagnostic)(using SourceFiles): Json =
    Json.obj(
      "level"          -> Json.fromString(DiagnosticLevel.token(d.level)),
      "category"       -> Json.fromString(DiagnosticCategory.token(d.category)),
      "message"        -> Json.fromString(d.message),
      "primarySpan"    -> d.primarySpan.fold(Json.Null)(spanJson),
      "relatedSpans"   -> Json.arr(d.relatedSpans.map(relatedSpanJson)*),
      "counterexample" -> d.counterexample.fold(Json.Null)(counterExampleJson),
      "suggestion"     -> optString(d.suggestion),
      "coreSpans"      -> Json.arr(d.coreSpans.map(relatedSpanJson)*),
      "narrative"      -> optString(d.narrative)
    )

  private[vowfox] def spanJson(s: span_t)(using files: SourceFiles): Json = s match
    case SpanT(a, b, c, d) =>
      val coordinates = Json.obj(
        "startLine" -> Json.fromBigInt(a),
        "startCol"  -> Json.fromBigInt(b),
        "endLine"   -> Json.fromBigInt(c),
        "endCol"    -> Json.fromBigInt(d)
      )
      files.fileFor(s).fold(coordinates)(path =>
        coordinates.mapObject(_.add("file", Json.fromString(path)))
      )

  private def relatedSpanJson(r: RelatedSpan)(using SourceFiles): Json =
    Json.obj(
      "span" -> spanJson(r.span),
      "note" -> Json.fromString(r.note)
    )

  private def counterExampleJson(ce: DecodedCounterExample): Json =
    Json.obj(
      "entities"       -> Json.arr(ce.entities.map(entityJson)*),
      "stateRelations" -> Json.arr(ce.stateRelations.map(relationJson)*),
      "stateConstants" -> Json.arr(ce.stateConstants.map(constantJson)*),
      "inputs"         -> Json.arr(ce.inputs.map(inputJson)*)
    )

  private def entityJson(e: DecodedEntity): Json =
    Json.obj(
      "sortName"   -> Json.fromString(e.sortName),
      "label"      -> Json.fromString(e.label),
      "rawElement" -> Json.fromString(e.rawElement),
      "fields"     -> Json.arr(e.fields.map(fieldJson)*)
    )

  private def fieldJson(f: DecodedEntityField): Json =
    Json.obj(
      "name"  -> Json.fromString(f.name),
      "value" -> valueJson(f.value)
    )

  private def valueJson(v: DecodedValue): Json =
    Json.obj(
      "display"     -> Json.fromString(v.display),
      "entityLabel" -> optString(v.entityLabel)
    )

  private def relationJson(r: DecodedRelation): Json =
    Json.obj(
      "stateName" -> Json.fromString(r.stateName),
      "side"      -> Json.fromString(r.side),
      "entries"   -> Json.arr(r.entries.map(relationEntryJson)*)
    )

  private def relationEntryJson(e: DecodedRelationEntry): Json =
    Json.obj(
      "key"   -> valueJson(e.key),
      "value" -> valueJson(e.value)
    )

  private def constantJson(c: DecodedConstant): Json =
    Json.obj(
      "stateName" -> Json.fromString(c.stateName),
      "side"      -> Json.fromString(c.side),
      "value"     -> valueJson(c.value)
    )

  private def inputJson(i: DecodedInput): Json =
    Json.obj(
      "name"  -> Json.fromString(i.name),
      "value" -> valueJson(i.value)
    )

  private def optString(o: Option[String]): Json =
    o.fold(Json.Null)(Json.fromString)
