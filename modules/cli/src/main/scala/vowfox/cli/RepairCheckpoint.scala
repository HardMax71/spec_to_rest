package vowfox.cli

import cats.effect.IO
import io.circe.Json
import io.circe.syntax.*
import vowfox.synth.AbortReason
import vowfox.synth.CegisBudget
import vowfox.synth.CegisOutcome
import vowfox.synth.DafnyCli
import vowfox.synth.FallbackOutcome
import vowfox.synth.IterationRecord
import vowfox.synth.PromptStrategy
import vowfox.synth.VerifierError

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption

private[cli] object RepairCheckpoint:
  final case class First(
      model: String,
      strategy: PromptStrategy,
      record: IterationRecord,
      timedOut: Boolean = false
  )

  def initial(
      model: String,
      strategy: PromptStrategy,
      outcome: CegisOutcome,
      timeout: Int
  ): Option[First] =
    val killed = outcome match
      case CegisOutcome.Aborted(AbortReason.VerifierBackendFailure(message, 1), _, _) =>
        message == DafnyCli.wallClockFailure(timeout)
      case _ => false
    outcome.history.records.headOption.map(First(model, strategy, _, killed))

  def initial(outcome: FallbackOutcome, timeout: Int): Option[First] =
    outcome.attempts.headOption.filter(_.firstInPlan).flatMap: attempt =>
      initial(attempt.model, attempt.strategy, attempt.cegisOutcome, timeout)

  def prepare(root: Option[String]): IO[Option[Path]] = root match
    case None => IO.pure(None)
    case Some(parent) =>
      IO.blocking:
        Some(Files.createDirectories(Path.of(parent)))

  private def diagnostic(error: VerifierError): Json =
    Json.obj(
      "category"       -> error.category.asJson,
      "message"        -> error.message.asJson,
      "line"           -> error.line.asJson,
      "column"         -> error.column.asJson,
      "relatedClause"  -> error.relatedClause.asJson,
      "counterexample" -> error.counterexample.asJson
    )

  // Freeze the first draw. A failed later retry must never replace a cache hit,
  // malformed first reply, or successful first attempt in the study denominator.
  private def exclusion(first: Option[First]): Option[String] = first match
    case None                                                                     => Some("no_attempt")
    case Some(f) if f.record.iteration == 0                                       => Some("cache")
    case Some(f) if f.record.iteration != 1 || f.record.localCheck                => Some("not_initial")
    case Some(f) if f.record.fullCandidate.isBlank                                => Some("malformed")
    case Some(f) if f.timedOut || f.record.errors.exists(_.category == "timeout") => Some("timeout")
    case Some(f) if f.record.errors.isEmpty                                       => Some("no_verifier_rejection")
    case _                                                                        => None

  private def rejected(f: First, budget: CegisBudget): Json =
    val r = f.record
    Json.obj(
      "model"        -> f.model.asJson,
      "strategy"     -> PromptStrategy.displayName(f.strategy).asJson,
      "diagnostics"  -> Json.fromValues(r.errors.map(diagnostic)),
      "inputTokens"  -> r.usage.inputTokens.asJson,
      "outputTokens" -> r.usage.outputTokens.asJson,
      "costUsd"      -> r.costUsd.asJson,
      "remaining" -> Json.obj(
        "iterations"   -> (budget.maxIterations - 1).asJson,
        "inputTokens"  -> (budget.maxInputTokens - r.usage.inputTokens).asJson,
        "outputTokens" -> (budget.maxOutputTokens - r.usage.outputTokens).asJson,
        "costUsd"      -> (BigDecimal(budget.maxCostUsd) - BigDecimal(r.costUsd)).asJson
      )
    )

  def write(
      parent: Path,
      opts: SynthVerifyOptions,
      budget: CegisBudget,
      first: Option[First]
  ): IO[Path] =
    IO.blocking:
      val dir    = Files.createTempDirectory(parent, "repair-")
      val reason = exclusion(first)
      val entry  = first.filter(_ => reason.isEmpty)
      entry.foreach: f =>
        val _ = Files.writeString(
          dir.resolve("failed.dfy"),
          f.record.fullCandidate,
          StandardOpenOption.CREATE_NEW
        )
      val metadata = Json.obj(
        "version"             -> 1.asJson,
        "operation"           -> opts.operation.asJson,
        "temperature"         -> opts.temperature.asJson,
        "maxTokensPerReply"   -> opts.maxTokens.asJson,
        "dafnyTimeoutSeconds" -> opts.dafnyTimeoutSec.asJson,
        "hints"               -> opts.hintsEnabled.asJson,
        "fallback"            -> opts.fallback.asJson,
        "excluded"            -> reason.asJson,
        "firstFailure"        -> entry.map(rejected(_, budget)).asJson
      )
      val _ = Files.writeString(
        dir.resolve("checkpoint.json"),
        metadata.spaces2 + "\n",
        StandardOpenOption.CREATE_NEW
      )
      dir

  def finish(
      directory: Option[Path],
      opts: SynthVerifyOptions,
      budget: CegisBudget,
      first: Option[First],
      status: ExitStatus,
      log: Logger
  ): IO[ExitStatus] =
    directory match
      case None => IO.pure(status)
      case Some(dir) =>
        write(dir, opts, budget, first).attempt.flatMap:
          case Left(_) =>
            IO.delay(log.error(s"Could not write repair checkpoint in $dir")).as(ExitStatus.Backend)
          case Right(saved) => IO.delay(log.info(s"Repair checkpoint in $saved")).as(status)
