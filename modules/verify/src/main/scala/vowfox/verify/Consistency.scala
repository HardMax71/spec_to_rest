package vowfox.verify

import cats.effect.IO
import cats.effect.syntax.all.*
import cats.syntax.all.*
import vowfox.ir.*
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.verify.alloy.AlloyBackend
import vowfox.verify.alloy.AlloyModule
import vowfox.verify.alloy.Render as AlloyRender
import vowfox.verify.alloy.Translator as AlloyTranslator
import vowfox.verify.certificates.DumpSink
import vowfox.verify.z3.SmokeCheckResult
import vowfox.verify.z3.SmtLib
import vowfox.verify.z3.Translator
import vowfox.verify.z3.TranslatorArtifact
import vowfox.verify.z3.WasmBackend
import vowfox.verify.z3.Z3CounterExample
import vowfox.verify.z3.Z3Script

enum CheckKind derives CanEqual:
  case Global, Requires, Enabled, Realizability, Feasibility, Preservation, Temporal

object CheckKind:
  def token(k: CheckKind): String = k match
    case Global        => "global"
    case Requires      => "requires"
    case Enabled       => "enabled"
    case Realizability => "realizability"
    case Feasibility   => "feasibility"
    case Preservation  => "preservation"
    case Temporal      => "temporal"

enum CheckOutcome derives CanEqual:
  case Sat, Unsat, Unknown, Skipped

object CheckOutcome:
  def fromStatus(s: CheckStatus): CheckOutcome =
    interpret(s, counterexample = false)

  private[verify] def interpret(s: CheckStatus, counterexample: Boolean): CheckOutcome =
    val raw = s match
      case CheckStatus.Sat     => Some(true)
      case CheckStatus.Unsat   => Some(false)
      case CheckStatus.Unknown => None
    checkVerdict(counterexample, raw) match
      case Some(true)  => Sat
      case Some(false) => Unsat
      case None        => Unknown

  def token(o: CheckOutcome): String = o match
    case Sat     => "sat"
    case Unsat   => "unsat"
    case Unknown => "unknown"
    case Skipped => "skipped"

final case class CheckResult(
    id: String,
    kind: CheckKind,
    tool: VerifierTool,
    operationName: Option[String],
    invariantName: Option[String],
    status: CheckOutcome,
    durationMs: Double,
    detail: Option[String],
    sourceSpans: List[span_t],
    diagnostic: Option[VerificationDiagnostic],
    trust: TrustLevel = TrustLevel.BestEffort
)

enum VerificationOutcome(val token: String) derives CanEqual:
  case Passed           extends VerificationOutcome("passed")
  case Violation        extends VerificationOutcome("violation")
  case Unknown          extends VerificationOutcome("unknown")
  case TranslationLimit extends VerificationOutcome("translation_limit")
  case TrustLimit       extends VerificationOutcome("trust_limit")
  case BackendError     extends VerificationOutcome("backend_error")

final case class ConsistencyReport(checks: List[CheckResult]):
  val outcome: VerificationOutcome =
    def skippedFor(category: DiagnosticCategory): Boolean =
      checks.exists(c =>
        c.status == CheckOutcome.Skipped && c.diagnostic.exists(_.category == category)
      )

    if checks.exists(_.diagnostic.exists(_.category == DiagnosticCategory.BackendError)) then
      VerificationOutcome.BackendError
    else if checks.exists(_.status == CheckOutcome.Unsat) then VerificationOutcome.Violation
    else if checks.exists(_.status == CheckOutcome.Unknown) then VerificationOutcome.Unknown
    else if skippedFor(DiagnosticCategory.TranslatorLimitation) then
      VerificationOutcome.TranslationLimit
    else if skippedFor(DiagnosticCategory.SoundnessLimitation) then VerificationOutcome.TrustLimit
    else if checks.nonEmpty && checks.forall(_.status == CheckOutcome.Sat) then
      VerificationOutcome.Passed
    else VerificationOutcome.Unknown

  val ok: Boolean = outcome == VerificationOutcome.Passed

  val complete: Boolean =
    checks.nonEmpty && outcome != VerificationOutcome.BackendError &&
      checks.forall(c => c.status == CheckOutcome.Sat || c.status == CheckOutcome.Unsat)

object Consistency:

  final private case class NamedInvariant(name: String, decl: invariant_decl)

  private enum CheckPlan:
    case Global(ir: service_ir)
    case Op(ir: service_ir, op: operation_decl, kind: CheckKind)
    case Preservation(ir: service_ir, op: operation_decl, inv: NamedInvariant)
    case Temporal(ir: service_ir, decl: temporal_decl)

  // Beta-reduce user function/predicate calls via the verified, capture-guarded
  // `inline_calls` desugar before classification. Done at the IR level here, not
  // in `Translator`, because the trust classifier runs `lower` on these raw exprs
  // to pick Sound-vs-best-effort: it must see the inlined body too, else a
  // now-verifiable call would still route best-effort. Capped fixpoint; a residual
  // `CallF` (recursive / binder-containing / capture-risky) stays best-effort.
  private[verify] def inlineExpr(
      fs: List[function_decl],
      ps: List[predicate_decl],
      expr: expr
  ): expr =
    def hasUserCall(e: expr): Boolean =
      allSubexprs(e).exists {
        case CallF(IdentifierF(nm, _), _, _) =>
          fs.exists(f => fncName(f) == nm) || ps.exists(p => prdName(p) == nm)
        case _ => false
      }
    @annotation.tailrec
    def loop(e: expr, fuel: Int): expr =
      if fuel <= 0 || !hasUserCall(e) then e
      else loop(inline_calls(fs, ps, e), fuel - 1)
    loop(expr, 16)

  private[verify] def inlineService(ir: service_ir): service_ir =
    val fs = svcFunctions(ir)
    val ps = svcPredicates(ir)
    if fs.isEmpty && ps.isEmpty then ir
    else
      def inl(e: expr): expr =
        inlineExpr(fs, ps, e)
      ir match
        // positional fields: ServiceIRFull g=operations i=invariants k=facts;
        // OperationDeclFull d=requires e=ensures; InvariantDeclFull b=body
        case s: ServiceIRFull =>
          s.copy(
            g = s.g.map { case op: OperationDeclFull =>
              op.copy(d = op.d.map(inl), e = op.e.map(inl))
            },
            i = s.i.map { case inv: InvariantDeclFull => inv.copy(b = inl(inv.b)) },
            k = s.k.map { case f: FactDeclFull => f.copy(b = inl(f.b)) }
          )

  def runConsistencyChecks(
      ir0: service_ir,
      config: VerificationConfig,
      dump: Option[DumpSink] = None
  ): IO[ConsistencyReport] =
    TransitionContracts.lower(ir0) match
      // Invalid transition bindings are input errors. The CLI reports them with
      // source locations before it calls this API. Direct callers must fail too.
      case Left(e)        => IO.raiseError(new IllegalArgumentException(e.message))
      case Right(lowered) => checkContracts(lowered, config, dump)

  private def checkContracts(
      source: ServiceIRFull,
      config: VerificationConfig,
      dump: Option[DumpSink]
  ): IO[ConsistencyReport] =
    val ir    = inlineService(source)
    val plans = planChecks(ir)
    val enums = Trust.enumNames(ir)
    // Z3's quantifier search depends on the context's declaration history.
    // Give each query the same clean context at every concurrency setting.
    def run(plan: CheckPlan): IO[CheckResult] =
      backendsResource.use: (wasm, alloy) =>
        executePlan(plan, wasm, alloy, config, dump, enums)
    val results =
      if config.maxParallel <= 1 then plans.traverse(run)
      else plans.parTraverseN(config.maxParallel)(run)
    results.map(rs => ConsistencyReport(rs.map(c => enrichSuggestion(c, ir, config))))

  private def enrichSuggestion(
      check: CheckResult,
      ir: service_ir,
      config: VerificationConfig
  ): CheckResult =
    check.diagnostic match
      case None => check
      case Some(diag) =>
        val op = check.operationName.flatMap(n =>
          svcOperations(ir).find(o => operName(o) == n)
        )
        val isInvariantBound = check.kind == CheckKind.Preservation
        val invDecl =
          if !isInvariantBound then None
          else
            check.invariantName.flatMap: n =>
              svcInvariants(ir)
                .find(i => invName(i).contains(n))
                .orElse(n.stripPrefix("inv_").toIntOption.flatMap(idx =>
                  svcInvariants(ir).lift(idx)
                ))
        val invDisplayName = if isInvariantBound then check.invariantName else None
        val newSuggestion: Option[String] =
          if !config.suggestions then None
          else
            diag.category match
              case DiagnosticCategory.TranslatorLimitation | DiagnosticCategory.BackendError =>
                diag.suggestion
              case _ =>
                Diagnostic.suggestionFor(
                  diag.category,
                  Diagnostic.SuggestionContext(
                    ir = ir,
                    op = op,
                    invariantDecl = invDecl,
                    operationName = check.operationName,
                    invariantName = invDisplayName,
                    counterexample = diag.counterexample,
                    checkId = check.id,
                    timeoutMs = config.timeoutMs,
                    coreSpans = diag.coreSpans
                  )
                )
        val newNarrative: Option[String] =
          if !config.narration then None
          else
            Narration.narrate(
              diag.category,
              Narration.Context(
                ir = ir,
                op = op,
                invariantDecl = invDecl,
                operationName = check.operationName,
                invariantName = invDisplayName,
                counterexample = diag.counterexample,
                coreSpans = diag.coreSpans
              )
            )
        check.copy(diagnostic =
          Some(diag.copy(suggestion = newSuggestion, narrative = newNarrative))
        )

  private def backendsResource: cats.effect.Resource[IO, (WasmBackend, AlloyBackend)] =
    for
      wasm  <- WasmBackend.make
      alloy <- AlloyBackend.make
    yield (wasm, alloy)

  private def planChecks(ir: service_ir): List[CheckPlan] =
    val builder = List.newBuilder[CheckPlan]
    builder += CheckPlan.Global(ir)
    val ops        = svcOperations(ir).sortBy(o => operName(o).toLowerCase)
    val invariants = enumerateInvariants(ir)
    for op <- ops do
      builder += CheckPlan.Op(ir, op, CheckKind.Requires)
      builder += CheckPlan.Op(ir, op, CheckKind.Enabled)
      val result = if Translator.supportsRealizability(ir, op) then CheckKind.Realizability
      else CheckKind.Feasibility
      builder += CheckPlan.Op(ir, op, result)
      for inv <- invariants do
        builder += CheckPlan.Preservation(ir, op, inv)
    for t <- svcTemporals(ir) do
      builder += CheckPlan.Temporal(ir, t)
    builder.result()

  private def executePlan(
      plan: CheckPlan,
      backend: WasmBackend,
      alloyBackend: AlloyBackend,
      config: VerificationConfig,
      dump: Option[DumpSink],
      enums: List[String]
  ): IO[CheckResult] =
    val trust = planTrust(plan, enums)
    plan match
      case CheckPlan.Global(ir) =>
        runGlobal(ir, backend, alloyBackend, config, dump, trust)
      case CheckPlan.Op(ir, op, kind) =>
        runOperationCheck(ir, op, kind, backend, alloyBackend, config, dump, trust)
      case CheckPlan.Preservation(ir, op, inv) =>
        runPreservationCheck(ir, op, inv, backend, alloyBackend, config, dump, trust)
      case CheckPlan.Temporal(ir, decl) =>
        runTemporalAlloy(ir, decl, alloyBackend, config, dump, trust)

  private def planTrust(plan: CheckPlan, enums: List[String]): TrustLevel = plan match
    case CheckPlan.Global(ir) =>
      TrustLevel.fromLifted(trustGlobal(enums, ir))
    case CheckPlan.Op(ir, op, CheckKind.Requires) =>
      TrustLevel.fromLifted(trustRequires(enums, op, ir))
    case CheckPlan.Op(ir, op, CheckKind.Enabled) =>
      TrustLevel.fromLifted(trustEnabled(enums, op, ir))
    case CheckPlan.Op(ir, op, CheckKind.Realizability | CheckKind.Feasibility) =>
      TrustLevel.fromLifted(foldTrust(enums, preservationAssumptions(op, ir)))
    case CheckPlan.Op(_, _, _) => TrustLevel.BestEffort
    case CheckPlan.Preservation(ir, op, inv) =>
      TrustLevel.fromLifted(trustPreservation(enums, op, inv.decl, ir))
    case CheckPlan.Temporal(_, _) => TrustLevel.BestEffort

  private def dumpZ3(
      dump: Option[DumpSink],
      id: String,
      script: Z3Script,
      timeoutMs: Long,
      outcome: CheckOutcome,
      rawStatus: CheckStatus,
      durationMs: Double
  ): Unit =
    dump.foreach: sink =>
      val timeout = if timeoutMs > 0 then Some(timeoutMs) else None
      sink.writeZ3(id, SmtLib.renderSmtLib(script, timeout), outcome, rawStatus, durationMs)

  private def dumpAlloy(
      dump: Option[DumpSink],
      id: String,
      source: String,
      outcome: CheckOutcome,
      rawStatus: CheckStatus,
      durationMs: Double
  ): Unit =
    dump.foreach(_.writeAlloy(id, source, outcome, rawStatus, durationMs))

  private def alloyCoreSpans(
      rendered: vowfox.verify.alloy.RenderedAlloy,
      result: vowfox.verify.alloy.AlloyCheckResult,
      kind: CheckKind
  ): List[RelatedSpan] =
    if result.corePositions.isEmpty then Nil
    else
      val noteForKind = contributionNote(kind)
      // De-duplicate by spec span; multiple Pos entries can map to the same fact.
      val seen = scala.collection.mutable.LinkedHashSet.empty[span_t]
      for
        pos  <- result.corePositions.toList
        span <- nearestSpanForLine(rendered.factSpans, pos.y)
        if seen.add(span)
      yield RelatedSpan(span, noteForKind)

  private def nearestSpanForLine(
      lineMap: Map[Int, span_t],
      line: Int
  ): Option[span_t] =
    if lineMap.contains(line) then lineMap.get(line)
    else
      // Pos.y can sit inside the body region; walk upward to the nearest fact entry.
      lineMap.keys.filter(_ <= line).maxOption.flatMap(lineMap.get)

  private def z3CoreSpans(
      script: Z3Script,
      result: SmokeCheckResult,
      kind: CheckKind
  ): List[RelatedSpan] =
    if result.unsatCoreTrackers.isEmpty then Nil
    else
      val noteForKind = contributionNote(kind)
      result.unsatCoreTrackers.flatMap: name =>
        name.stripPrefix("_t_").toIntOption.flatMap: idx =>
          script.assertions.lift(idx).flatMap(_.spanOpt).map: span =>
            RelatedSpan(span, noteForKind)
      .distinctBy(_.span)

  private def enumerateInvariants(ir: service_ir): List[NamedInvariant] =
    svcInvariants(ir).zipWithIndex.map: (inv, i) =>
      NamedInvariant(invName(inv).getOrElse(s"inv_$i"), inv)

  final private case class CheckMeta(
      id: String,
      kind: CheckKind,
      operationName: Option[String],
      invariantName: Option[String],
      sourceSpans: List[span_t],
      op: Option[operation_decl],
      invariantDecl: Option[invariant_decl]
  )

  private def runGlobal(
      ir: service_ir,
      backend: WasmBackend,
      alloyBackend: AlloyBackend,
      config: VerificationConfig,
      dump: Option[DumpSink],
      trust: TrustLevel
  ): IO[CheckResult] =
    val sourceSpans = svcInvariants(ir).flatMap(invSpan) ++ ServiceFacts.spans(ir)
    val tool        = Classifier.classifyGlobal(ir)
    val meta        = CheckMeta("global", CheckKind.Global, None, None, sourceSpans, None, None)
    if tool == VerifierTool.Alloy then
      runAlloyCheck(
        ir,
        meta,
        AlloyTranslator.translateGlobal(ir, config.alloyScope),
        alloyBackend,
        config,
        dump,
        trust,
        CheckOutcome.fromStatus
      )
    else if trust == TrustLevel.BestEffort then
      IO.pure(soundnessSkipped(ir, meta, stateAssumptions(ir)))
    else
      runZ3Check(
        ir,
        meta,
        tool,
        Translator.translate(ir),
        backend,
        config,
        dump,
        trust,
        CheckOutcome.fromStatus,
        captureModel = false
      )

  private def runOperationCheck(
      ir: service_ir,
      op: operation_decl,
      kind: CheckKind,
      backend: WasmBackend,
      alloyBackend: AlloyBackend,
      config: VerificationConfig,
      dump: Option[DumpSink],
      trust: TrustLevel
  ): IO[CheckResult] =
    val kindStr = kind match
      case CheckKind.Requires      => "requires"
      case CheckKind.Enabled       => "enabled"
      case CheckKind.Realizability => "realizable"
      case CheckKind.Feasibility   => "feasible"
      case _                       => "?"
    val id          = s"${operName(op)}.$kindStr"
    val sourceSpans = operationCheckSpans(op, kind, ir)
    val tool = kind match
      case CheckKind.Requires => Classifier.classifyRequires(op, ir)
      case CheckKind.Enabled  => Classifier.classifyEnabled(op, ir)
      case CheckKind.Feasibility =>
        VerifierTool.fromLifted(foldVerifier(preservationAssumptions(op, ir)))
      case _ => VerifierTool.Z3
    val meta = CheckMeta(id, kind, Some(operName(op)), None, sourceSpans, Some(op), None)
    if tool == VerifierTool.Alloy then
      val moduleIO: IO[Either[VerifyError.AlloyTranslator, AlloyModule]] = kind match
        case CheckKind.Requires =>
          AlloyTranslator.translateOperationRequires(ir, op, config.alloyScope)
        case CheckKind.Enabled =>
          AlloyTranslator.translateOperationEnabled(ir, op, config.alloyScope)
        case CheckKind.Feasibility =>
          AlloyTranslator.translateOperationFeasibility(ir, op, config.alloyScope)
        case _ =>
          IO.pure(Left(VerifyError.AlloyTranslator(s"runOperationCheck: unexpected kind $kind")))
      runAlloyCheck(ir, meta, moduleIO, alloyBackend, config, dump, trust, CheckOutcome.fromStatus)
    else if trust == TrustLevel.BestEffort then
      val formulas = kind match
        case CheckKind.Requires => operationRequires(op) ++ factBodies(ir)
        case CheckKind.Enabled  => operationRequires(op) ++ stateAssumptions(ir)
        case _                  => preservationAssumptions(op, ir)
      IO.pure(soundnessSkipped(ir, meta, formulas))
    else
      val scriptIO: IO[Either[VerifyError.Translator, Z3Script]] = kind match
        case CheckKind.Requires => Translator.translateOperationRequires(ir, op)
        case CheckKind.Enabled  => Translator.translateOperationEnabled(ir, op)
        case CheckKind.Realizability | CheckKind.Feasibility =>
          Translator.translateOperationResult(ir, op, kind == CheckKind.Realizability)
        case _ =>
          IO.pure(Left(VerifyError.Translator(s"runOperationCheck: unexpected kind $kind")))
      runZ3Check(
        ir,
        meta,
        tool,
        scriptIO,
        backend,
        config,
        dump,
        trust,
        if kind == CheckKind.Realizability then invertStatus else CheckOutcome.fromStatus,
        captureModel = kind == CheckKind.Realizability
      )

  private def runPreservationCheck(
      ir: service_ir,
      op: operation_decl,
      inv: NamedInvariant,
      backend: WasmBackend,
      alloyBackend: AlloyBackend,
      config: VerificationConfig,
      dump: Option[DumpSink],
      trust: TrustLevel
  ): IO[CheckResult] =
    val id          = s"${operName(op)}.preserves.${inv.name}"
    val sourceSpans = preservationSpans(op, inv.decl) ++ ServiceFacts.spans(ir)
    val tool        = Classifier.classifyPreservation(op, inv.decl, ir)
    val meta = CheckMeta(
      id,
      CheckKind.Preservation,
      Some(operName(op)),
      Some(inv.name),
      sourceSpans,
      Some(op),
      Some(inv.decl)
    )
    if tool == VerifierTool.Alloy then
      runAlloyCheck(
        ir,
        meta,
        AlloyTranslator.translateOperationPreservation(ir, op, inv.decl, config.alloyScope),
        alloyBackend,
        config,
        dump,
        trust,
        invertStatus
      )
    else if trust == TrustLevel.BestEffort then
      val formulas = invariantBody(inv.decl) :: preservationAssumptions(op, ir)
      IO.pure(soundnessSkipped(ir, meta, formulas))
    else
      runZ3Check(
        ir,
        meta,
        tool,
        Translator.translateOperationPreservation(ir, op, inv.decl),
        backend,
        config,
        dump,
        trust,
        invertStatus,
        captureModel = true
      )

  private def runTemporalAlloy(
      ir: service_ir,
      decl: temporal_decl,
      alloyBackend: AlloyBackend,
      config: VerificationConfig,
      dump: Option[DumpSink],
      trust: TrustLevel
  ): IO[CheckResult] =
    val id = s"temporal.${tmpName(decl)}"
    val meta = CheckMeta(
      id,
      CheckKind.Temporal,
      None,
      Some(tmpName(decl)),
      tmpSpan(decl).toList ++ ServiceFacts.spans(ir),
      None,
      None
    )
    // `always(P)` is checked as `I and not P` (unsat = holds), `eventually(P)` as
    // `I and P` (sat = holds), so the outcome mapping depends on the translation kind.
    AlloyTranslator.translateTemporal(ir, decl, config.alloyScope).flatMap:
      case Left(err) =>
        IO.pure(skippedCheck(
          id,
          CheckKind.Temporal,
          VerifierTool.Alloy,
          None,
          Some(tmpName(decl)),
          meta.sourceSpans,
          DiagnosticCategory.TranslatorLimitation,
          err.message,
          trust,
          err.span
        ))
      case Right(translation) =>
        val outcomeOf = translation.kind match
          case AlloyTranslator.TemporalKind.Always     => invertStatus
          case AlloyTranslator.TemporalKind.Eventually => CheckOutcome.fromStatus
        runAlloyCheck(
          ir,
          meta,
          IO.pure(Right(translation.module)),
          alloyBackend,
          config,
          dump,
          trust,
          outcomeOf
        )

  private def runZ3Check(
      ir: service_ir,
      meta: CheckMeta,
      tool: VerifierTool,
      scriptIO: IO[Either[VerifyError.Translator, Z3Script]],
      backend: WasmBackend,
      config: VerificationConfig,
      dump: Option[DumpSink],
      trust: TrustLevel,
      outcomeOf: CheckStatus => CheckOutcome,
      captureModel: Boolean
  ): IO[CheckResult] =
    scriptIO.flatMap:
      case Left(err) =>
        IO.pure(skippedCheck(
          meta.id,
          meta.kind,
          tool,
          meta.operationName,
          meta.invariantName,
          meta.sourceSpans,
          DiagnosticCategory.TranslatorLimitation,
          err.message,
          trust,
          err.span
        ))
      case Right(script) =>
        val checkConfig = if captureModel then config.copy(captureModel = true) else config
        // Tracking every quantified clause can make Z3 return unknown for a satisfiable
        // transition. Request a core only after establishing that no witness exists.
        val checked =
          if meta.kind != CheckKind.Feasibility || !config.captureCore then
            backend.check(script, checkConfig)
          else
            backend.check(script, checkConfig.copy(captureCore = false)).flatMap:
              case Right(r) if r.status == CheckStatus.Unsat =>
                backend.check(script, checkConfig).map:
                  case Right(core) if core.status == r.status =>
                    Right(core.copy(durationMs = r.durationMs + core.durationMs))
                  case _ => Right(r)
              case result => IO.pure(result)
        checked.flatMap:
          case Left(err) =>
            IO.pure(skippedCheck(
              meta.id,
              meta.kind,
              tool,
              meta.operationName,
              meta.invariantName,
              meta.sourceSpans,
              DiagnosticCategory.BackendError,
              err.message,
              trust
            ))
          case Right(result) =>
            val outcome = outcomeOf(result.status)
            IO.blocking(
              dumpZ3(
                dump,
                meta.id,
                script,
                config.timeoutMs,
                outcome,
                result.status,
                result.durationMs
              )
            ).as(finalizeCheck(FinalizeArgs(
              id = meta.id,
              kind = meta.kind,
              tool = tool,
              operationName = meta.operationName,
              invariantName = meta.invariantName,
              rawStatus = result.status,
              outcome = outcome,
              durationMs = result.durationMs,
              sourceSpans = meta.sourceSpans,
              ir = ir,
              invariantDecl = meta.invariantDecl,
              op = meta.op,
              trust = trust,
              smokeResult = if captureModel then Some(result) else None,
              artifact = if captureModel then Some(script.artifact) else None,
              coreSpans = z3CoreSpans(script, result, meta.kind)
            )))

  private def runAlloyCheck(
      ir: service_ir,
      meta: CheckMeta,
      moduleIO: IO[Either[VerifyError.AlloyTranslator, AlloyModule]],
      alloyBackend: AlloyBackend,
      config: VerificationConfig,
      dump: Option[DumpSink],
      trust: TrustLevel,
      outcomeOf: CheckStatus => CheckOutcome
  ): IO[CheckResult] =
    moduleIO.flatMap:
      case Left(err) =>
        IO.pure(skippedCheck(
          meta.id,
          meta.kind,
          VerifierTool.Alloy,
          meta.operationName,
          meta.invariantName,
          meta.sourceSpans,
          DiagnosticCategory.TranslatorLimitation,
          err.message,
          trust,
          err.span
        ))
      case Right(module) =>
        val rendered = AlloyRender.renderWithLineMap(module)
        alloyBackend.check(
          rendered.source,
          commandIdx = 0,
          timeoutMs = config.timeoutMs,
          captureCore = config.captureCore
        ).flatMap:
          case Left(err) =>
            IO.pure(skippedCheck(
              meta.id,
              meta.kind,
              VerifierTool.Alloy,
              meta.operationName,
              meta.invariantName,
              meta.sourceSpans,
              DiagnosticCategory.BackendError,
              err.message,
              trust
            ))
          case Right(result) =>
            val outcome = outcomeOf(result.status)
            IO.blocking(
              dumpAlloy(dump, meta.id, rendered.source, outcome, result.status, result.durationMs)
            ).as(finalizeCheck(FinalizeArgs(
              id = meta.id,
              kind = meta.kind,
              tool = VerifierTool.Alloy,
              operationName = meta.operationName,
              invariantName = meta.invariantName,
              rawStatus = result.status,
              outcome = outcome,
              durationMs = result.durationMs,
              sourceSpans = meta.sourceSpans,
              ir = ir,
              invariantDecl = meta.invariantDecl,
              op = meta.op,
              trust = trust,
              coreSpans = alloyCoreSpans(rendered, result, meta.kind)
            )))

  final private case class FinalizeArgs(
      id: String,
      kind: CheckKind,
      tool: VerifierTool,
      operationName: Option[String],
      invariantName: Option[String],
      rawStatus: CheckStatus,
      outcome: CheckOutcome,
      durationMs: Double,
      sourceSpans: List[span_t],
      ir: service_ir,
      invariantDecl: Option[invariant_decl],
      op: Option[operation_decl],
      trust: TrustLevel,
      smokeResult: Option[SmokeCheckResult] = None,
      artifact: Option[TranslatorArtifact] = None,
      coreSpans: List[RelatedSpan] = Nil
  )

  private def finalizeCheck(args: FinalizeArgs): CheckResult =
    val detail     = detailFor(args.kind, args.operationName, args.invariantName, args.outcome, args.ir)
    val diagnostic = buildDiagnostic(args)
    CheckResult(
      id = args.id,
      kind = args.kind,
      tool = args.tool,
      operationName = args.operationName,
      invariantName = args.invariantName,
      status = args.outcome,
      durationMs = args.durationMs,
      detail = detail,
      sourceSpans = args.sourceSpans,
      diagnostic = diagnostic,
      trust = args.trust
    )

  private def buildDiagnostic(args: FinalizeArgs): Option[VerificationDiagnostic] =
    if args.outcome == CheckOutcome.Sat || args.outcome == CheckOutcome.Skipped then None
    else
      categoryFor(args.kind, args.rawStatus).map: category =>
        val factsBySpan = ServiceFacts.related(args.ir).map(r => r.span -> r).toMap
        val counterexample =
          if category == DiagnosticCategory.InvariantViolationByOperation || args.kind == CheckKind.Realizability
          then
            for
              smoke    <- args.smokeResult
              model    <- smoke.model
              artifact <- args.artifact
            yield Z3CounterExample.decode(model, smoke.sortMap, smoke.funcMap, artifact, args.ir)
          else None
        VerificationDiagnostic(
          level = DiagnosticLevel.Error,
          category = category,
          message = messageFor(category, args.operationName, args.invariantName, args.ir),
          primarySpan = primarySpanFor(args),
          relatedSpans = relatedSpansFor(args),
          counterexample = counterexample,
          suggestion = Diagnostic.suggestionFor(category),
          coreSpans = args.coreSpans.map(core => factsBySpan.getOrElse(core.span, core))
        )

  private def categoryFor(kind: CheckKind, status: CheckStatus): Option[DiagnosticCategory] =
    if status == CheckStatus.Unknown then Some(DiagnosticCategory.SolverTimeout)
    else
      (kind, status) match
        case (CheckKind.Global, CheckStatus.Unsat) =>
          Some(DiagnosticCategory.ContradictoryInvariants)
        case (CheckKind.Requires, CheckStatus.Unsat) =>
          Some(DiagnosticCategory.UnsatisfiablePrecondition)
        case (CheckKind.Enabled, CheckStatus.Unsat)     => Some(DiagnosticCategory.UnreachableOperation)
        case (CheckKind.Realizability, CheckStatus.Sat) => Some(DiagnosticCategory.MissingResult)
        case (CheckKind.Feasibility, CheckStatus.Unsat) =>
          Some(DiagnosticCategory.InfeasibleContract)
        case (CheckKind.Preservation, CheckStatus.Sat) =>
          Some(DiagnosticCategory.InvariantViolationByOperation)
        case _ => None

  private def messageFor(
      category: DiagnosticCategory,
      op: Option[String],
      inv: Option[String],
      ir: service_ir
  ): String = category match
    case DiagnosticCategory.ContradictoryInvariants =>
      if svcFacts(ir).isEmpty then "invariants are jointly unsatisfiable — no valid state exists"
      else s"no state satisfies all ${ServiceFacts.constraints(ir)}"
    case DiagnosticCategory.UnsatisfiablePrecondition =>
      s"'requires' of operation '${op.getOrElse("?")}' is unsatisfiable under the spec's base constraints"
    case DiagnosticCategory.UnreachableOperation =>
      s"operation '${op.getOrElse("?")}' is unreachable — no valid pre-state satisfies both the ${ServiceFacts.constraints(ir)} and its 'requires'"
    case DiagnosticCategory.MissingResult =>
      s"operation '${op.getOrElse("?")}' admits a pre-state and input with no legal result"
    case DiagnosticCategory.InfeasibleContract =>
      s"no transition satisfies the contract of '${op.getOrElse("?")}' in this encoding"
    case DiagnosticCategory.InvariantViolationByOperation =>
      s"operation '${op.getOrElse("?")}' violates invariant '${inv.getOrElse("?")}'"
    case DiagnosticCategory.SolverTimeout =>
      "solver could not decide the check within the timeout"
    case DiagnosticCategory.TranslatorLimitation =>
      "verifier does not yet support a construct used by this check"
    case DiagnosticCategory.BackendError =>
      "solver backend error"
    case DiagnosticCategory.SoundnessLimitation =>
      "check skipped: outside the verified subset"

  private def primarySpanFor(args: FinalizeArgs): Option[span_t] =
    if args.kind == CheckKind.Preservation && args.invariantDecl.isDefined then
      args.op.flatMap(operSpan).orElse(args.invariantDecl.flatMap(invSpan))
    else if args.kind == CheckKind.Global then
      args.sourceSpans.headOption
    else args.op.flatMap(operSpan)

  private def relatedSpansFor(args: FinalizeArgs): List[RelatedSpan] =
    val out = List.newBuilder[RelatedSpan]
    if args.kind == CheckKind.Realizability || args.kind == CheckKind.Feasibility then
      args.op.toList.flatMap(operEnsures).zipWithIndex.foreach: (clause, i) =>
        spanOf(clause).foreach(s =>
          out += RelatedSpan(s, s"postcondition ${i + 1}: ${PrettyPrint.expr(clause)}")
        )
    if args.kind == CheckKind.Preservation then
      args.invariantDecl.flatMap(invSpan).foreach: s =>
        out += RelatedSpan(s, s"invariant '${args.invariantName.getOrElse("?")}' declared here")
    if args.kind == CheckKind.Global then
      svcInvariants(args.ir).zipWithIndex.drop(1).foreach: (inv, i) =>
        invSpan(inv).foreach: s =>
          out += RelatedSpan(s, s"invariant '${invName(inv).getOrElse(s"inv_$i")}'")
    val primary = primarySpanFor(args)
    out ++= ServiceFacts.related(args.ir).filterNot(r => primary.contains(r.span))
    out.result()

  private def operationCheckSpans(
      op: operation_decl,
      kind: CheckKind,
      ir: service_ir
  ): List[span_t] =
    val out = List.newBuilder[span_t]
    operSpan(op).foreach(out += _)
    for r <- operRequires(op) do spanOf(r).foreach(out += _)
    out ++= ServiceFacts.spans(ir)
    if kind == CheckKind.Realizability || kind == CheckKind.Feasibility then
      out ++= operEnsures(op).flatMap(spanOf)
    if kind != CheckKind.Requires then
      for inv <- svcInvariants(ir) do invSpan(inv).foreach(out += _)
    out.result()

  private def preservationSpans(op: operation_decl, inv: invariant_decl): List[span_t] =
    val out = List.newBuilder[span_t]
    operSpan(op).foreach(out += _)
    invSpan(inv).foreach(out += _)
    for e <- operEnsures(op) do spanOf(e).foreach(out += _)
    out.result()

  private def invertStatus(status: CheckStatus): CheckOutcome =
    CheckOutcome.interpret(status, counterexample = true)

  private def soundnessSkipped(
      ir: service_ir,
      meta: CheckMeta,
      formulas: List[expr]
  ): CheckResult =
    // The extracted trust classifier returns a flag. Locate the first unsupported
    // formula only on skipped checks so successful checks do no extra translation.
    val enums = Trust.enumNames(ir)
    def outside(e: expr): Boolean =
      Trust.classify(enums, e) == TrustLevel.BestEffort

    @scala.annotation.tailrec
    def narrow(e: expr): expr =
      // Descend through operators without stripping a quantifier or its bindings.
      e match
        case _: BinaryOpF | _: UnaryOpF =>
          subexprs(e).find(child => spanOf(child).isDefined && outside(child)) match
            case Some(child) => narrow(child)
            case None        => e
        case _ => e

    val unsupported = formulas.find(outside).map(narrow)
    val location    = unsupported.flatMap(spanOf)
    val message = unsupported match
      case Some(e) => s"no verified translation for ${PrettyPrint.expr(e)}"
      case None    => "a required expression has no verified translation"
    val diagnostic = VerificationDiagnostic(
      level = DiagnosticLevel.Warning,
      category = DiagnosticCategory.SoundnessLimitation,
      message = s"check '${meta.id}' skipped: $message",
      primarySpan = location.orElse(meta.sourceSpans.headOption),
      relatedSpans = Nil,
      counterexample = None,
      suggestion = Diagnostic.suggestionFor(DiagnosticCategory.SoundnessLimitation)
    )
    CheckResult(
      id = meta.id,
      kind = meta.kind,
      tool = VerifierTool.Z3,
      operationName = meta.operationName,
      invariantName = meta.invariantName,
      status = CheckOutcome.Skipped,
      durationMs = 0.0,
      detail = Some(s"soundness-limitation: $message"),
      sourceSpans = (meta.sourceSpans ++ location).distinct,
      diagnostic = Some(diagnostic),
      trust = TrustLevel.BestEffort
    )

  private def skippedCheck(
      id: String,
      kind: CheckKind,
      tool: VerifierTool,
      operationName: Option[String],
      invariantName: Option[String],
      sourceSpans: List[span_t],
      category: DiagnosticCategory,
      message: String,
      trust: TrustLevel,
      errorSpan: Option[span_t] = None
  ): CheckResult =
    val isTranslator = category == DiagnosticCategory.TranslatorLimitation
    val status: CheckOutcome =
      if isTranslator then CheckOutcome.Skipped else CheckOutcome.Unknown
    val detail =
      if isTranslator then Some(s"translator limitation: $message")
      else Some(s"backend error: $message")
    val diagnostic = VerificationDiagnostic(
      level = if isTranslator then DiagnosticLevel.Warning else DiagnosticLevel.Error,
      category = category,
      message =
        if isTranslator then s"translator limitation on check '$id': $message"
        else s"solver backend error on check '$id': $message",
      primarySpan = errorSpan.orElse(sourceSpans.headOption),
      relatedSpans = Nil,
      counterexample = None,
      suggestion = Diagnostic.suggestionFor(category)
    )
    CheckResult(
      id = id,
      kind = kind,
      tool = tool,
      operationName = operationName,
      invariantName = invariantName,
      status = status,
      durationMs = 0.0,
      detail = detail,
      sourceSpans = sourceSpans,
      diagnostic = Some(diagnostic),
      trust = trust
    )

  private def contributionNote(kind: CheckKind): String = kind match
    case CheckKind.Global                                => "contributing invariant"
    case CheckKind.Requires                              => "contributing requires clause"
    case CheckKind.Enabled                               => "contributing assertion"
    case CheckKind.Realizability | CheckKind.Feasibility => "contributing contract clause"
    case CheckKind.Preservation                          => "contributing assertion"
    case CheckKind.Temporal                              => "contributing assertion"

  private def detailFor(
      kind: CheckKind,
      op: Option[String],
      inv: Option[String],
      outcome: CheckOutcome,
      ir: service_ir
  ): Option[String] = (kind, outcome) match
    case (CheckKind.Feasibility, CheckOutcome.Sat) =>
      Some(
        "One transition exists. Checking every input is unsupported for this state or result type."
      )
    case (_, CheckOutcome.Sat | CheckOutcome.Skipped) => None
    case (CheckKind.Realizability, CheckOutcome.Unsat) =>
      Some("an admissible pre-state and input have no legal output or post-state")
    case (CheckKind.Feasibility, CheckOutcome.Unsat) =>
      Some("no feasible transition in the solver encoding")
    case (CheckKind.Realizability | CheckKind.Feasibility, CheckOutcome.Unknown) =>
      Some("the solver could not decide whether a result exists")
    case (CheckKind.Preservation, CheckOutcome.Unsat) =>
      Some(
        s"operation '${op.getOrElse("?")}' does not preserve invariant '${inv.getOrElse("?")}' — counterexample found"
      )
    case (CheckKind.Preservation, CheckOutcome.Unknown) =>
      Some(
        s"solver could not decide preservation of invariant '${inv.getOrElse("?")}' by operation '${op.getOrElse("?")}'"
      )
    case (CheckKind.Global, CheckOutcome.Unsat) =>
      if svcFacts(ir).isEmpty then
        Some("invariants are jointly contradictory — no valid state exists")
      else Some(s"no state satisfies all ${ServiceFacts.constraints(ir)}")
    case (CheckKind.Global, CheckOutcome.Unknown) =>
      Some(
        s"solver could not decide whether the ${ServiceFacts.constraints(ir)} can hold together within the timeout"
      )
    case (CheckKind.Requires, CheckOutcome.Unsat) =>
      Some(
        s"'requires' of operation '${op.getOrElse("?")}' is unsatisfiable under the spec's base constraints — the operation can never fire"
      )
    case (CheckKind.Requires, CheckOutcome.Unknown) =>
      Some(
        s"solver could not decide 'requires' satisfiability for operation '${op.getOrElse("?")}'"
      )
    case (CheckKind.Enabled, CheckOutcome.Unsat) =>
      Some(
        s"operation '${op.getOrElse("?")}' is dead — no valid pre-state satisfies both the ${ServiceFacts.constraints(ir)} and its 'requires'"
      )
    case (CheckKind.Enabled, CheckOutcome.Unknown) =>
      Some(s"solver could not decide enablement for operation '${op.getOrElse("?")}'")
    case (CheckKind.Temporal, CheckOutcome.Unsat) =>
      Some(
        s"temporal property '${inv.getOrElse("?")}' does not hold under the ${ServiceFacts.constraints(ir)} at the current Alloy scope"
      )
    case (CheckKind.Temporal, CheckOutcome.Unknown) =>
      Some(
        s"solver could not decide temporal property '${inv.getOrElse("?")}' within the timeout"
      )
