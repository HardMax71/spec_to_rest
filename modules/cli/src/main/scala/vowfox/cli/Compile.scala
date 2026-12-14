package vowfox.cli

import cats.effect.IO
import vowfox.cli.ExitStatus.given
import vowfox.codegen.DafnyKernel
import vowfox.codegen.Emit
import vowfox.codegen.EmitOptions
import vowfox.codegen.OperationBinding
import vowfox.codegen.RefinementDiagnostics
import vowfox.codegen.migration.Dialect
import vowfox.codegen.migration.Revision
import vowfox.codegen.migration.SchemaDiff
import vowfox.convention.Classify
import vowfox.convention.RelationStorage
import vowfox.dafny.Generator as DafnyGenerator
import vowfox.ir.SourceFiles
import vowfox.ir.generated.VowfoxGenerated.LlmSynthesis
import vowfox.ir.generated.VowfoxGenerated.ServiceIRFull
import vowfox.ir.generated.VowfoxGenerated.classificationOperationName
import vowfox.ir.generated.VowfoxGenerated.classificationStrategy
import vowfox.ir.generated.VowfoxGenerated.migration_op
import vowfox.ir.generated.VowfoxGenerated.operation_classification
import vowfox.ir.generated.VowfoxGenerated.synthesis_strategy
import vowfox.profile.Annotate
import vowfox.profile.LanguageId
import vowfox.profile.ProfiledService
import vowfox.profile.TargetKey
import vowfox.synth.Cache
import vowfox.synth.CacheOutcome
import vowfox.synth.DafnyCli
import vowfox.synth.DafnyTranslateCli
import vowfox.synth.FileAssembly
import vowfox.synth.TargetLanguage
import vowfox.synth.TranslatedDafny
import vowfox.testgen.Strategies
import vowfox.testgen.SupportedTargets
import vowfox.testgen.TestEmit
import vowfox.verify.VerificationConfig

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardOpenOption
import scala.util.control.NonFatal

final case class GenerationLimits(
    maxTokens: Int,
    maxIter: Int,
    maxCostUsd: Double,
    maxOutputTokens: Long
)

final case class CompileOptions(
    target: String,
    outDir: String,
    ignoreVerify: Boolean = false,
    withTests: Boolean = true,
    strictStrategies: Boolean = false,
    withSynthesis: Boolean = false,
    synthesisModel: String = "claude-sonnet-4-6",
    synthesisTemperature: Double = 1.0,
    synthesisCacheDir: Option[String] = None,
    dafnyBin: Option[String] = None,
    dafnyTranslateTimeoutSec: Int = 60,
    allowSkeletons: Boolean = false,
    synthesisPartial: Boolean = false,
    dryRun: Boolean = false,
    requireImplemented: Boolean = false,
    generation: Option[GenerationLimits] = None
)

object Compile:

  private def isLlmSynthesis(s: synthesis_strategy): Boolean = s match
    case _: LlmSynthesis => true
    case _               => false

  def run(specFile: String, opts: CompileOptions, log: Logger): IO[ExitStatus] =
    val downgrade       = opts.withTests && !SupportedTargets.supports(opts.target)
    val resolvedOpts    = if downgrade then opts.copy(withTests = false) else opts
    val downgradeNotice = Check.testDowngradeNotice(opts.target, downgrade, log)
    val warnIfStrictWithoutTests =
      if resolvedOpts.strictStrategies && !resolvedOpts.withTests then
        IO.delay(
          log.warn(
            "--strict-strategies has no effect without test generation; ignoring"
          )
        )
      else IO.unit
    if opts.dryRun && opts.generation.nonEmpty then
      IO.delay(log.error("--dry-run cannot request provider calls with --synthesize-missing")).as(
        ExitStatus.Violations
      )
    else downgradeNotice *> warnIfStrictWithoutTests *> runImpl(specFile, resolvedOpts, log)

  private def runImpl(specFile: String, opts: CompileOptions, log: Logger): IO[ExitStatus] =
    Check.withValidatedIR(specFile, log): (ir, _, sourceFiles) =>
      val gate =
        if opts.ignoreVerify then
          IO.delay(log.warn("proceeding without verification (--ignore-verify)"))
            .as(ExitStatus.Ok)
        else Verify.runGate(specFile, ir, VerificationConfig.Default, log, sourceFiles)
      gate.flatMap:
        case ok if ok == ExitStatus.Ok && vowfox.ir.RelationClosure.firstUse(ir).isDefined =>
          Check.generationError(specFile, log)
        case ok if ok == ExitStatus.Ok =>
          val strictGate =
            if opts.withTests && opts.strictStrategies then
              val unhandled = Strategies.forIR(ir).filter(_.skipped.nonEmpty)
              if unhandled.isEmpty then IO.pure(ExitStatus.Ok)
              else
                IO.delay {
                  log.error(
                    "--strict-strategies: type aliases / enums with incomplete strategy synthesis (no convention override registered):"
                  )
                  unhandled.foreach: s =>
                    log.error(s"  ${s.typeName}: ${s.skipped.mkString("; ")}")
                }.as(ExitStatus.Violations)
            else IO.pure(ExitStatus.Ok)

          strictGate.flatMap:
            case strictOk if strictOk == ExitStatus.Ok =>
              emitProject(specFile, ir, sourceFiles, opts, log)
            case strictCode => IO.pure(strictCode)
        case gateCode =>
          IO.delay(
            log.error(
              s"$specFile: code generation blocked by the verification gate (exit ${gateCode.code}); " +
                "re-run with --ignore-verify to generate without verifying"
            )
          ).as(gateCode)

  private def emitProject(
      specFile: String,
      ir: ServiceIRFull,
      sourceFiles: SourceFiles,
      opts: CompileOptions,
      log: Logger
  ): IO[ExitStatus] =
    val profiledBase = Annotate.buildProfiledService(ir, opts.target)
    val kernelStep   = buildKernel(specFile, profiledBase, sourceFiles, opts, log)

    kernelStep.flatMap:
      case Left(code) => IO.pure(code)
      case Right(plan) =>
        val maybeKernel = plan.bundle
        val profiled =
          maybeKernel match
            case Some(b) => Annotate.attachDafnyMethods(profiledBase, b.bindings, b.candidates)
            case None    => profiledBase
        IO.blocking {
          val outRoot          = Paths.get(opts.outDir)
          val previousSnapshot = SnapshotIO.readSnapshot(outRoot, log)
          val existingRevs     = Revision.discover(outRoot, opts.target)
          val routed           = Set.newBuilder[String]
          val emitOpts = EmitOptions(
            dafnyKernel = maybeKernel.map(_.kernel),
            previousSnapshot = previousSnapshot,
            existingRevisions = existingRevs,
            onKernelRoute = name => { routed += name; () }
          )
          val baseFiles   = Emit.emitProject(profiled, emitOpts)
          val implemented = routed.result()
          val rows        = Implementation.report(profiled, implemented, plan.skeletons, plan.unavailable)
          Implementation.logReport(rows, log)
          warnOnDialectDegradations(profiled, log)
          RefinementDiagnostics.warnings(profiled).foreach(s => log.warn(s))
          RelationStorage.warnings(profiled.ir).foreach(s => log.warn(s))
          previousSnapshot.foreach: prev =>
            val ops = SchemaDiff.compute(prev, profiled.schema)
            warnOnDestructiveOps(ops, log)
          val testFiles = if opts.withTests then
            val operations = profiled.operations.map: op =>
              if implemented(op.operationName) && !plan.skeletons(op.operationName) then op
              else op.copy(dafnyMethod = None, dafnyCandidates = Nil)
            val testSources = TestEmit.sources(specFile, sourceFiles)
            TestEmit.emit(profiled.copy(operations = operations), testSources)
          else Nil
          val files = baseFiles ++ testFiles
          if plan.requiredMissing.nonEmpty && !opts.synthesisPartial then
            plan.requiredMissing.toList.sorted.foreach(missingVerifiedBodyError(
              specFile,
              _,
              opts,
              log
            ))
            ExitStatus.Violations
          else if opts.requireImplemented && rows.exists(!_._2.complete) then
            log.error("--require-implemented: missing implementations for " + rows.collect {
              case (name, status) if !status.complete => name
            }.mkString(", "))
            ExitStatus.Violations
          else if opts.dryRun then
            val plans = if Files.isDirectory(outRoot) then Plan.classify(files, outRoot)
            else files.map(f => FilePlan(FileAction.Create, f.path))
            val t = Plan.tally(plans)
            log.data(Plan.render(plans, log.palette))
            log.success(
              s"dry-run: ${t.total} files planned for ${opts.outDir} " +
                s"(create=${t.create} update=${t.update} unchanged=${t.unchanged} preserve=${t.preserved} delete=${t.deleted})"
            )
            ExitStatus.Ok
          else
            Files.createDirectories(outRoot)
            files.foreach: f =>
              val target = outRoot.resolve(f.path)
              Option(target.getParent).foreach(Files.createDirectories(_))
              if f.preserve && Files.exists(target) then ()
              else
                Files.writeString(
                  target,
                  f.content,
                  StandardOpenOption.CREATE,
                  StandardOpenOption.TRUNCATE_EXISTING
                )
            Plan.staleChecks(files, outRoot).foreach: stale =>
              Files.deleteIfExists(outRoot.resolve(stale.path))
              log.info(s"removed obsolete ${stale.path}")
            log.success(s"wrote ${files.length} files to ${opts.outDir}")
            ExitStatus.Ok
        }.handleErrorWith:
          case NonFatal(e) =>
            IO.delay(
              log.error(s"$specFile: ${Option(e.getMessage).getOrElse(e.toString)}")
            ).as(ExitStatus.Violations)
          case e => IO.raiseError(e)

  final private case class KernelPlan(
      bundle: Option[KernelBundle] = None,
      unavailable: Map[String, String] = Map.empty,
      skeletons: Set[String] = Set.empty,
      requiredMissing: Set[String] = Set.empty
  )

  final private case class KernelBundle(
      kernel: DafnyKernel,
      bindings: Map[String, String],
      candidates: Map[String, List[vowfox.profile.CandidateInput]]
  )

  private def buildKernel(
      specFile: String,
      service: ProfiledService,
      sourceFiles: SourceFiles,
      opts: CompileOptions,
      log: Logger
  ): IO[Either[ExitStatus, KernelPlan]] =
    val ir = service.ir
    val synthOps =
      Classify.classifyOperations(ir).filter(c => isLlmSynthesis(classificationStrategy(c)))
    if !opts.withSynthesis && opts.generation.isEmpty then
      val disabled = synthOps.map(c =>
        classificationOperationName(c) -> "no direct handler, verified bodies disabled"
      ).toMap
      IO.pure(Right(KernelPlan(unavailable = disabled)))
    else if synthOps.isEmpty then IO.pure(Right(KernelPlan()))
    else
      DafnyGenerator.generate(ir) match
        case Left(dErr) =>
          IO.delay(log.error(s"$specFile: ${Check.dafnyError(dErr, sourceFiles)}"))
            .as(Left(ExitStatus.Translator))
        case Right(dafny) =>
          val skipped = dafny.skipped.toMap
          val direct  = Implementation.direct(service)
          val needed = synthOps.filterNot: c =>
            val name = classificationOperationName(c)
            direct(name) || skipped.contains(name)
          val root =
            opts.synthesisCacheDir.map(Paths.get(_)).getOrElse(Cache.defaultRoot(Paths.get("")))
          val headers = dafny.methods.map(m => m.name -> m).toMap
          def lookup: IO[Map[String, FileAssembly.MethodPart]] =
            IO.defer(loadBodies(needed, headers, root, opts))
          prepareBodies(needed, opts.generation, lookup)((missing, limits) =>
            Synth.generateMissing(specFile, missing, dafny, opts, limits, log)
          ).flatMap:
            case Left(code) => IO.pure(Left(code))
            case Right(bodies) =>
              val absent = needed.map(classificationOperationName).toSet -- bodies.keySet
              val plan = KernelPlan(
                unavailable =
                  skipped ++ absent.map(_ -> "no verified body in the selected cache"),
                skeletons =
                  bodies.collect { case (n, b) if b.outcome == CacheOutcome.Skeleton => n }.toSet,
                requiredMissing = absent
              )
              if absent.nonEmpty && !opts.synthesisPartial then
                val deferred = bodies.keys.map(_ -> "assembly blocked by missing bodies").toMap
                IO.pure(Right(plan.copy(unavailable = plan.unavailable ++ deferred)))
              else if bodies.isEmpty then IO.pure(Right(plan))
              else assembleKernel(specFile, opts, log, plan, bodies, needed, dafny)

  private[cli] def prepareBodies(
      needed: List[operation_classification],
      generation: Option[GenerationLimits],
      lookup: IO[Map[String, FileAssembly.MethodPart]]
  )(generate: (List[operation_classification], GenerationLimits) => IO[ExitStatus])
      : IO[Either[ExitStatus, Map[String, FileAssembly.MethodPart]]] =
    val allowed  = needed.map(classificationOperationName).toSet
    val selected = lookup.map(_.filter((name, _) => allowed(name)))
    selected.flatMap: cached =>
      val missing = needed.filterNot(c =>
        cached.get(classificationOperationName(c)).exists(_.outcome == CacheOutcome.Verified)
      )
      generation match
        case Some(limits) if missing.nonEmpty =>
          generate(missing, limits).flatMap:
            case ExitStatus.Ok | ExitStatus.Violations => selected.map(Right(_))
            case code                                  => IO.pure(Left(code))
        case _ => IO.pure(Right(cached))

  private def assembleKernel(
      specFile: String,
      opts: CompileOptions,
      log: Logger,
      plan: KernelPlan,
      bodies: Map[String, FileAssembly.MethodPart],
      liftableOps: List[operation_classification],
      dafny: vowfox.dafny.DafnyOutput
  ): IO[Either[ExitStatus, KernelPlan]] =
    val boundOps =
      liftableOps.filter(c => bodies.contains(classificationOperationName(c)))
    FileAssembly.spliceAll(dafny.text, bodies) match
      case Left(failure) =>
        IO.delay(log.error(s"$specFile: splice failed: ${failure.message}"))
          .as(Left(ExitStatus.Translator))
      case Right(fullDfy) =>
        val required = bodies.collect {
          case (name, part) if part.outcome == CacheOutcome.Verified => name
        }.toSet
        resolveDafnyAndTranslate(specFile, dafny.text, fullDfy, required, opts, log).map: r =>
          r.map: translated =>
            val bindings = boundOps
              .map: c =>
                val n = classificationOperationName(c)
                n -> n
              .toMap
            val (packagePath, files) = kernelTargetLanguage(opts.target) match
              case TargetLanguage.Go =>
                (DafnyKernel.GoDefaultPackagePath, translated.files)
              case TargetLanguage.JavaScript =>
                (DafnyKernel.JsDefaultPackagePath, translated.files)
              case TargetLanguage.Python =>
                val rewritten = DafnyKernel.rewritePythonImports(translated.files)
                val withShim =
                  if rewritten.values.exists(_.contains("_externs import ")) then
                    rewritten + ("_externs.py" -> DafnyKernel.PythonExternShim)
                  else rewritten
                (DafnyKernel.PythonDefaultPackagePath, withShim)
            val kernel = DafnyKernel(
              packagePath = packagePath,
              files = files,
              bindings = bindings.toList
                .sortBy(_._1)
                .map((n, p) => OperationBinding(n, p))
            )
            val candidates = dafny.methods
              .filter(m => bindings.contains(m.name))
              .map: m =>
                m.name -> m.candidates.map(c =>
                  vowfox.profile.CandidateInput(
                    c.param,
                    c.output,
                    c.field,
                    c.sampleLength,
                    c.sampleCharset
                  )
                )
              .toMap
            plan.copy(bundle = Some(KernelBundle(kernel, bindings, candidates)))

  private def loadBodies(
      operations: List[operation_classification],
      headers: Map[String, vowfox.dafny.DafnyMethodHeader],
      root: Path,
      opts: CompileOptions
  ): IO[Map[String, FileAssembly.MethodPart]] =
    def open(dir: Path): IO[Option[Cache]] =
      if Files.isDirectory(dir) then Cache.make(dir).map(Some(_)) else IO.pure(None)
    def read(
        cache: Option[Cache],
        name: String,
        key: vowfox.synth.CacheKey,
        outcome: CacheOutcome
    ): IO[Option[FileAssembly.MethodPart]] =
      cache.fold(IO.pure(Option.empty[FileAssembly.MethodPart]))(
        _.lookup(key).map(_.filter(_.outcome == outcome).map(methodPartOf(_, name)))
      )
    for
      verified  <- open(Cache.verifiedRoot(root))
      skeletons <- if opts.allowSkeletons then open(Cache.skeletonsRoot(root)) else IO.pure(None)
      bodies <-
        operations.foldLeft(IO.pure(Map.empty[String, FileAssembly.MethodPart])): (acc, op) =>
          val name = classificationOperationName(op)
          headers.get(name) match
            case None => acc
            case Some(header) =>
              val key = Cache.keyFor(header, opts.synthesisModel, opts.synthesisTemperature)
              acc.flatMap: previous =>
                read(verified, name, key, CacheOutcome.Verified).flatMap:
                  case Some(body) => IO.pure(previous.updated(name, body))
                  case None =>
                    read(skeletons, name, key, CacheOutcome.Skeleton).map(_.fold(previous)(body =>
                      previous.updated(name, body)
                    ))
    yield bodies

  // The verifier checked body and helper declarations spliced together, so the
  // kernel assembly must splice the same pair; the helpers live only in the
  // cached candidate block. Skeleton entries are the exception: their
  // candidate is the whole spliced file (not an LLM block), so everything
  // before the method is module content, and their halt-stub bodies need no
  // helpers anyway.
  private[cli] def methodPartOf(
      entry: vowfox.synth.CacheEntry,
      opName: String
  ): FileAssembly.MethodPart =
    val helpers =
      if entry.outcome == vowfox.synth.CacheOutcome.Skeleton then ""
      else vowfox.synth.ResponseParser.helperSection(entry.candidate, opName)
    FileAssembly.MethodPart(entry.body, helpers, entry.outcome)

  private def missingVerifiedBodyError(
      specFile: String,
      opName: String,
      opts: CompileOptions,
      log: Logger
  ): Unit =
    log.error(
      s"$specFile: no verified body cached for '$opName' " +
        s"(model=${opts.synthesisModel}, temp=${opts.synthesisTemperature}). " +
        s"Run: cli/run synth verify $specFile --operation $opName " +
        s"--model ${opts.synthesisModel} --temperature ${opts.synthesisTemperature}"
    )

  private def resolveDafnyAndTranslate(
      specFile: String,
      skeleton: String,
      fullDfy: String,
      required: Set[String],
      opts: CompileOptions,
      log: Logger
  ): IO[Either[ExitStatus, TranslatedDafny]] =
    DafnyCli.resolveBinary(opts.dafnyBin).flatMap:
      case Left(msg) =>
        IO.delay(log.error(s"$specFile: $msg")).as(Left(ExitStatus.Backend))
      case Right(binary) =>
        def translate: IO[Either[ExitStatus, TranslatedDafny]] =
          DafnyTranslateCli.make(binary).use: translator =>
            val lang = kernelTargetLanguage(opts.target)
            translator.translate(fullDfy, lang, opts.dafnyTranslateTimeoutSec).map:
              case Left(err) =>
                log.error(s"$specFile: dafny translate failed: $err")
                Left(ExitStatus.Backend)
              case Right(out) => Right(out)

        if required.isEmpty then translate
        else
          // The cache key only locates a candidate. Check the exact assembled
          // source with the same Dafny executable that will translate it.
          DafnyCli.make(binary).use: verifier =>
            verifier.verify(fullDfy, opts.dafnyTranslateTimeoutSec).flatMap:
              case Left(msg) =>
                IO.delay(log.error(s"$specFile: dafny verify failed: $msg")).as(
                  Left(ExitStatus.Backend)
                )
              case Right(run) =>
                run.implementationErrors(skeleton, required) match
                  case Nil => translate
                  case error :: _ =>
                    IO.delay(log.error(
                      s"$specFile: cached synthesis failed verification (${required.toList.sorted.mkString(", ")}): ${run.diagnostic(error)}. Rerun synthesis with a fresh cache."
                    )).as(Left(ExitStatus.Violations))

  // The Dafny kernel's target language follows the compile target's language
  // through the one slug grammar (TargetKey); the CLI constructs the slug from
  // validated flags, so the Python default is the unreachable-parse fallback.
  private def kernelTargetLanguage(target: String): TargetLanguage =
    TargetKey.parse(target).toOption match
      case Some(key) =>
        key.language match
          case LanguageId.Python => TargetLanguage.Python
          case LanguageId.Go     => TargetLanguage.Go
          case LanguageId.Ts     => TargetLanguage.JavaScript
      case None => TargetLanguage.Python

  private def warnOnDialectDegradations(profiled: ProfiledService, log: Logger): Unit =
    val dialect     = Dialect.forDatabase(profiled.profile.database)
    val diagnostics = dialect.schemaDiagnostics(profiled.schema)
    diagnostics.foreach: d =>
      log.warn(s"[${dialect.id}] ${d.message}")

  private def warnOnDestructiveOps(ops: List[migration_op], log: Logger): Unit =
    val destructive = SchemaDiff.destructive(ops)
    if destructive.nonEmpty then
      log.warn(
        s"migration contains ${destructive.size} destructive change(s); " +
          "review the generated migration before applying to populated data"
      )
      destructive.foreach: op =>
        log.warn(s"  - ${SchemaDiff.describeDestructive(op)}")
