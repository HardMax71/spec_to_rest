package vowfox.cli

import cats.effect.IO
import vowfox.convention.DiagnosticLevel as ConvDiagLevel
import vowfox.convention.Validate
import vowfox.dafny.DafnyError
import vowfox.ir.SourceFiles
import vowfox.ir.TransitionContracts
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.lint.Lint
import vowfox.lint.LintDiagnostic
import vowfox.lint.LintLevel
import vowfox.parser.SpecLoader

object Check:

  private[cli] def dafnyError(error: DafnyError, files: SourceFiles): String =
    def location(span: span_t): String = span match
      case SpanT(line, col, _, _) =>
        val prefix = files.fileFor(span).fold("")(_ + ":")
        s"$prefix$line:$col"
    val loc     = error.span.fold("")(span => s" at ${location(span)}")
    val related = error.related.fold("")(span => s" (also declared at ${location(span)})")
    s"Dafny generation failed$loc: ${error.message}$related"

  def run(specFile: String, log: Logger): IO[ExitStatus] =
    withValidatedIR(specFile, log): (ir, _, _) =>
      IO.delay {
        log.success(
          s"$specFile: valid (${svcOperations(ir).length} operations, ${svcEntities(ir).length} entities, ${svcInvariants(ir).length} invariants)"
        )
      }.as(ExitStatus.Ok)

  private[cli] def generationGate(
      ir: ServiceIRFull,
      target: String,
      specFile: String,
      log: Logger
  ): IO[ExitStatus] =
    val failure = if vowfox.ir.RelationClosure.firstUse(ir).isDefined then
      Some(vowfox.ir.RelationClosure.unsupported)
    else if vowfox.convention.Idempotency.operations(ir).nonEmpty ||
      vowfox.convention.UploadBinding.bindings(ir).nonEmpty
    then
      val service = vowfox.profile.Annotate.buildProfiledService(ir, target)
      vowfox.codegen.IdempotencySupport.unsupported(service)
        .orElse(vowfox.codegen.UploadSupport.unsupported(service))
    else None
    failure match
      case None          => IO.pure(ExitStatus.Ok)
      case Some(message) => IO.delay(log.error(s"$specFile: $message")).as(ExitStatus.Translator)

  private[cli] def withValidatedIR(
      specFile: String,
      log: Logger,
      invalid: (List[LintDiagnostic], SourceFiles) => IO[ExitStatus] =
        (_, _) => IO.pure(ExitStatus.Violations)
  )(k: (ServiceIRFull, List[LintDiagnostic], SourceFiles) => IO[ExitStatus]): IO[ExitStatus] =
    load(specFile, log).flatMap:
      case (Left(errors), files) => report(specFile, log, errors, files) *> invalid(errors, files)
      case (Right(ir), files) =>
        val conventions =
          Validate.validateConventions(svcConventions(ir), ir) ++
            Validate.validateRoutes(ir) ++ Validate.validateSecurity(ir)
        val diagnostics = conventions.map { d =>
          val level = d.level match
            case ConvDiagLevel.Error   => LintLevel.Error
            case ConvDiagLevel.Warning => LintLevel.Warning
          LintDiagnostic("convention", level, d.message, d.span)
        } ++ Lint.run(ir)
        report(specFile, log, diagnostics, files) *> (
          if diagnostics.exists(_.level == LintLevel.Error) then invalid(diagnostics, files)
          else
            TransitionContracts.lower(ir) match
              case Right(lowered) => k(lowered, diagnostics, files)
              case Left(e) =>
                val error = LintDiagnostic("transition", LintLevel.Error, e.message, e.span)
                report(specFile, log, List(error), files) *> invalid(diagnostics :+ error, files)
        )

  private[cli] def withParsedIR(specFile: String, log: Logger)(
      k: (ServiceIRFull, SourceFiles) => IO[ExitStatus]
  ): IO[ExitStatus] =
    load(specFile, log).flatMap:
      case (Left(errors), files) => report(specFile, log, errors, files).as(ExitStatus.Violations)
      case (Right(ir), files)    => k(ir, files)

  private def report(
      specFile: String,
      log: Logger,
      diagnostics: List[LintDiagnostic],
      files: SourceFiles
  ): IO[Unit] =
    IO.delay:
      diagnostics.foreach: d =>
        val loc = d.span.collect { case span @ SpanT(line, col, _, _) =>
          s"${files.fileFor(span).getOrElse(specFile)}:$line:$col: "
        }.getOrElse("")
        val message = s"${d.message} [${d.code}]"
        d.level match
          case LintLevel.Warning => log.warn(s"${loc}warning: $message")
          case LintLevel.Error   => log.error(s"$loc$message")

  private def load(
      specFile: String,
      log: Logger
  ): IO[(Either[List[LintDiagnostic], ServiceIRFull], SourceFiles)] =
    val allowImports = !sys.env.contains("VOWFOX_SINGLE_FILE")
    SpecLoader.load(specFile, allowImports).timed.map: (elapsed, result) =>
      log.verbose(s"Loaded spec in ${elapsed.toMillis}ms")
      val ir = result.value.left.map(_.map(e =>
        LintDiagnostic(e.code, LintLevel.Error, e.message, e.span)
      ))
      (ir, result.files)

  private[cli] def testDowngradeNotice(target: String, downgrade: Boolean, log: Logger): IO[Unit] =
    if downgrade then
      IO.delay(
        log.warn(
          s"target $target does not support native test generation; skipping " +
            "(pass --no-tests to silence this warning)"
        )
      )
    else IO.unit
