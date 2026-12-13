package vowfox.cli

import cats.effect.IO
import cats.effect.Resource
import vowfox.cli.ExitStatus.given
import vowfox.ir.VerifyError
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.parser.Builder
import vowfox.parser.Parse
import vowfox.verify.*
import vowfox.verify.Diagnostic.formatDiagnostic
import vowfox.verify.alloy.Render as AlloyRender
import vowfox.verify.alloy.Translator as AlloyTranslator
import vowfox.verify.certificates.DumpSink
import vowfox.verify.z3.SmtLib
import vowfox.verify.z3.Translator

import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Paths

final case class VerifyOptions(
    timeoutMs: Long,
    dumpSmt: Boolean,
    dumpSmtOut: Option[String],
    dumpAlloy: Boolean = false,
    dumpAlloyOut: Option[String] = None,
    alloyScope: Int = 5,
    dumpVc: Option[String] = None,
    explain: Boolean = false,
    json: Boolean = false,
    jsonOut: Option[String] = None,
    parallel: Option[Int] = None,
    suggestions: Boolean = true,
    narration: Boolean = true
)

object Verify:

  def run(
      specFile: String,
      opts: VerifyOptions,
      log: Logger,
      stdout: PrintStream = System.out
  ): IO[ExitStatus] =
    val wantsJson = opts.json || opts.jsonOut.isDefined
    val wantsDump =
      opts.dumpSmt || opts.dumpSmtOut.isDefined || opts.dumpAlloy || opts.dumpAlloyOut.isDefined
    if wantsJson && wantsDump then
      IO.delay {
        log.error(
          "--json / --json-out cannot be combined with --dump-smt / --dump-alloy " +
            "(dump flags short-circuit before checks run; JSON output requires a full run)"
        )
      }.as(ExitStatus.Violations)
    else
      Check.readSource(specFile, log).flatMap:
        case Left(code) => IO.pure(code)
        case Right(source) =>
          val tParse0 = System.nanoTime()
          Parse.parseSpec(source).flatMap { parsedE =>
            IO.delay(log.verbose(f"Parsed in ${(System.nanoTime() - tParse0) / 1_000_000.0}%.0fms"))
              .flatMap: _ =>
                parsedE match
                  case Left(VerifyError.Parse(errors)) =>
                    IO.delay {
                      errors.foreach: e =>
                        log.error(s"$specFile:${e.line}:${e.column}: ${e.message}")
                    }.as(ExitStatus.Violations)
                  case Right(parsed) =>
                    val tBuild0 = System.nanoTime()
                    Builder.buildIR(parsed.tree).flatMap:
                      case Left(err) =>
                        IO.delay(log.error(Check.renderBuildError(specFile, err)))
                          .as(ExitStatus.Violations)
                      case Right(ir) =>
                        IO.delay(
                          log.verbose(
                            f"Built IR in ${(System.nanoTime() - tBuild0) / 1_000_000.0}%.0fms"
                          )
                        ) >> runWithIR(specFile, ir, opts, log, stdout)
          }

  private def runWithIR(
      specFile: String,
      ir: service_ir,
      opts: VerifyOptions,
      log: Logger,
      stdout: PrintStream
  ): IO[ExitStatus] =
    if opts.dumpSmt || opts.dumpSmtOut.isDefined then
      dumpSmtFlow(specFile, ir, opts, log, stdout)
    else if opts.dumpAlloy || opts.dumpAlloyOut.isDefined then
      dumpAlloyFlow(specFile, ir, opts, log, stdout)
    else
      verifyFlow(specFile, ir, opts, log, stdout)

  private def dumpSmtFlow(
      specFile: String,
      ir: service_ir,
      opts: VerifyOptions,
      log: Logger,
      stdout: PrintStream
  ): IO[ExitStatus] =
    val tTrans0 = System.nanoTime()
    Translator.translate(ir).flatMap:
      case Left(err) =>
        IO.delay(log.error(s"$specFile: translator limitation: ${err.message}"))
          .as(ExitStatus.Translator)
      case Right(script) =>
        val transMs = (System.nanoTime() - tTrans0) / 1_000_000.0
        IO.delay(
          log.verbose(
            f"Translated IR to Z3 script: ${script.sorts.length} sorts, ${script.funcs.length} function decls, ${script.assertions.length} assertions (${transMs}%.0fms)"
          )
        ) >> {
          val timeout = if opts.timeoutMs > 0 then Some(opts.timeoutMs) else None
          val smt     = SmtLib.renderSmtLib(script, timeout)
          opts.dumpSmtOut match
            case Some(path) =>
              IO.blocking(Files.writeString(Paths.get(path), smt))
                .productR(IO.delay(log.success(s"Wrote SMT-LIB to $path")))
                .as(ExitStatus.Ok)
            case None =>
              IO.blocking { stdout.print(smt); stdout.flush() }.as(ExitStatus.Ok)
        }

  private def dumpAlloyFlow(
      specFile: String,
      ir: service_ir,
      opts: VerifyOptions,
      log: Logger,
      stdout: PrintStream
  ): IO[ExitStatus] =
    AlloyTranslator.translateGlobal(ir, opts.alloyScope).flatMap:
      case Left(err) =>
        IO.delay(log.error(s"$specFile: alloy translator: ${err.message}"))
          .as(ExitStatus.Translator)
      case Right(module) =>
        val source = AlloyRender.render(module)
        opts.dumpAlloyOut match
          case Some(path) =>
            IO.blocking(Files.writeString(Paths.get(path), source))
              .productR(IO.delay(log.success(s"Wrote Alloy source to $path")))
              .as(ExitStatus.Ok)
          case None =>
            IO.blocking { stdout.print(source); stdout.flush() }.as(ExitStatus.Ok)

  private def openDumpSink(
      specFile: String,
      opts: VerifyOptions,
      log: Logger
  ): Resource[IO, Either[ExitStatus, Option[DumpSink]]] =
    opts.dumpVc match
      case None =>
        Resource.pure(Right(None))
      case Some(p) =>
        DumpSink.openResource(Paths.get(p)).evalMap:
          case Left(err) =>
            IO.delay(log.error(s"$specFile: ${err.message}"))
              .as(Left(ExitStatus.Backend))
          case Right(sink) =>
            IO.delay(log.verbose(s"Writing per-check VC artifacts to ${sink.dir}"))
              .as(Right(Some(sink)))

  private def verifyFlow(
      specFile: String,
      ir: service_ir,
      opts: VerifyOptions,
      log: Logger,
      stdout: PrintStream
  ): IO[ExitStatus] =
    IO.delay(log.verbose(s"Timeout: ${opts.timeoutMs}ms")) >>
      IO.delay(log.verbose(s"Alloy scope: ${opts.alloyScope}")) >>
      openDumpSink(specFile, opts, log).use:
        case Left(code) => IO.pure(code)
        case Right(sink) =>
          val maxParallel = opts.parallel.getOrElse(VerificationConfig.defaultParallelism)
          IO.delay(log.verbose(s"Max parallel: $maxParallel")) >> {
            val tRun0 = System.nanoTime()
            Consistency.runConsistencyChecks(
              ir,
              VerificationConfig(
                timeoutMs = opts.timeoutMs,
                alloyScope = opts.alloyScope,
                captureCore = opts.explain,
                maxParallel = maxParallel,
                suggestions = opts.suggestions,
                narration = opts.narration
              ),
              sink
            ).flatMap { report =>
              val totalMs = (System.nanoTime() - tRun0) / 1_000_000.0
              val writeIndex = sink match
                case Some(s) =>
                  IO.blocking(s.writeIndex(specFile, totalMs, report.ok)) >>
                    IO.delay(
                      log.success(
                        s"Wrote ${s.entryCount} VC artifacts and verdicts.json to ${s.dir}"
                      )
                    )
                case None => IO.unit
              writeIndex >> {
                if opts.json || opts.jsonOut.isDefined then
                  emitJson(specFile, report, totalMs, opts, log, stdout)
                else reportConsistency(specFile, report, totalMs, log)
              }
            }
          }

  private def emitJson(
      specFile: String,
      report: ConsistencyReport,
      totalMs: Double,
      opts: VerifyOptions,
      log: Logger,
      stdout: PrintStream
  ): IO[ExitStatus] =
    val rendered = JsonReport.render(JsonReport.toJson(specFile, report, totalMs))
    val write = opts.jsonOut match
      case Some(path) =>
        IO.blocking(Files.writeString(Paths.get(path), rendered)).void >>
          IO.delay(log.success(s"Wrote JSON report to $path"))
      case None =>
        IO.blocking { stdout.print(rendered); stdout.flush() }
    write.as(ExitStatus.forVerification(report.outcome))

  def runGate(
      specFile: String,
      ir: service_ir,
      config: VerificationConfig,
      log: Logger
  ): IO[ExitStatus] =
    val tRun0 = System.nanoTime()
    Consistency.runConsistencyChecks(ir, config, None).flatMap: report =>
      val totalMs = (System.nanoTime() - tRun0) / 1_000_000.0
      reportConsistency(specFile, report, totalMs, log)

  private[cli] def reportConsistency(
      specFile: String,
      report: ConsistencyReport,
      totalMs: Double,
      log: Logger
  ): IO[ExitStatus] =
    IO.delay {
      val checks = report.checks
      val witnessOnly =
        checks.filter(c => c.kind == CheckKind.Feasibility && c.status == CheckOutcome.Sat)
      if witnessOnly.nonEmpty then
        val names = witnessOnly.flatMap(_.operationName).mkString(", ")
        log.warn(
          s"Verified one feasible transition for $names. Checking every input is unsupported for these operations."
        )
      val passes   = checks.count(_.status == CheckOutcome.Sat)
      val skipped  = checks.count(_.status == CheckOutcome.Skipped)
      val failures = checks.length - passes - skipped
      val status   = ExitStatus.forVerification(report.outcome)

      val translatorSkipped = checks.count: c =>
        c.status == CheckOutcome.Skipped &&
          c.diagnostic.exists(_.category == DiagnosticCategory.TranslatorLimitation)
      val soundnessSkipped = checks.count: c =>
        c.status == CheckOutcome.Skipped &&
          c.diagnostic.exists(_.category == DiagnosticCategory.SoundnessLimitation)
      val otherSkipped = skipped - translatorSkipped - soundnessSkipped
      def skipBreakdown: String =
        val parts =
          (if translatorSkipped > 0 then List(s"$translatorSkipped translator coverage")
           else Nil) ++
            (if soundnessSkipped > 0 then List(s"$soundnessSkipped soundness coverage") else Nil) ++
            (if otherSkipped > 0 then List(s"$otherSkipped other") else Nil)
        if parts.isEmpty then "" else parts.mkString(" (", "; ", ")")

      if status == ExitStatus.Ok then
        log.success(
          f"$specFile: $passes/${checks.length} consistency checks passed (${totalMs}%.0fms)"
        )
        checks.foreach(c => log.verbose(formatCheckLine(c)))
      else
        if failures == 0 && skipped > 0 then
          log.warn(
            f"$specFile: $passes/${checks.length} checks passed; $skipped skipped$skipBreakdown (${totalMs}%.0fms)"
          )
        else
          log.error(
            f"$specFile: $failures failure(s), $skipped skipped$skipBreakdown in ${checks.length} consistency checks (${totalMs}%.0fms)"
          )

        checks.foreach: c =>
          if c.status == CheckOutcome.Sat then log.verbose(formatCheckLine(c))
          else
            c.diagnostic match
              case Some(diag) =>
                if c.status == CheckOutcome.Skipped then
                  log.warn("")
                  log.warn(formatDiagnostic(diag, specFile))
                else
                  log.error("")
                  log.error(formatDiagnostic(diag, specFile))
              case None =>
                log.error(formatCheckLine(c))

        val explain = s"$specFile: exit ${status.code} (${status.label}): ${status.meaning}"
        if status == ExitStatus.Violations || status == ExitStatus.Backend then log.error(explain)
        else log.warn(explain)
        log.info(ExitStatus.legend)
      status
    }

  private def formatCheckLine(c: CheckResult): String =
    val icon = c.status match
      case CheckOutcome.Sat     => "✔"
      case CheckOutcome.Skipped => "·"
      case _                    => "✘"
    val statusStr = c.status match
      case CheckOutcome.Sat     => "sat"
      case CheckOutcome.Unsat   => "unsat"
      case CheckOutcome.Unknown => "unknown"
      case CheckOutcome.Skipped => "skipped"
    val tag      = s"[${VerifierTool.token(c.tool)}]".padTo(7, ' ')
    val trustTag = s"[${TrustLevel.token(c.trust)}]".padTo(13, ' ')
    val id       = c.id.padTo(28, ' ')
    val status   = statusStr.padTo(8, ' ')
    val duration = f"${c.durationMs}%.0fms".reverse.padTo(8, ' ').reverse
    val detail   = c.detail.map(d => s" — $d").getOrElse("")
    s"  $icon $tag $trustTag $id $status $duration$detail"
