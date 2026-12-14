package vowfox.synth

import cats.effect.IO

final case class FallbackBudget(
    promptStrategies: List[PromptStrategy] = PromptStrategy.FallbackOrder,
    modelLadder: List[String] = Nil,
    sharedCostCapUsd: Double = 1.00,
    sharedInputTokenCap: Long = 100_000L,
    sharedOutputTokenCap: Long = 50_000L
) derives CanEqual

object FallbackBudget:
  val Default: FallbackBudget = FallbackBudget()

final case class AttemptRecord(
    strategy: PromptStrategy,
    model: String,
    cegisOutcome: CegisOutcome,
    costUsd: Double,
    inputTokens: Long,
    outputTokens: Long,
    firstInPlan: Boolean = true
) derives CanEqual

sealed trait FallbackOutcome derives CanEqual:
  def attempts: List[AttemptRecord]

object FallbackOutcome:

  final case class Verified(
      body: String,
      fullCandidate: String,
      finalStrategy: PromptStrategy,
      finalModel: String,
      cegisIterations: Int,
      attempts: List[AttemptRecord]
  ) extends FallbackOutcome

  final case class SkeletonOnly(
      body: String,
      fullCandidate: String,
      reason: String,
      attempts: List[AttemptRecord]
  ) extends FallbackOutcome

final class FallbackOrchestrator(
    provider: LlmProvider,
    verifier: DafnyVerifier,
    cache: Option[Cache],
    skeletonCache: Option[Cache],
    tracker: Tracker,
    perAttemptBudget: CegisBudget,
    fallbackBudget: FallbackBudget,
    dafnyTimeoutSec: Int = 60,
    withHints: Boolean = false
):

  def run(req: SynthRequest): IO[FallbackOutcome] =
    val ladder =
      if fallbackBudget.modelLadder.isEmpty then List(req.model) else fallbackBudget.modelLadder
    val plan =
      for
        model <- ladder
        strat <- fallbackBudget.promptStrategies
      yield (model, strat)
    runPlan(req, plan, Nil, None)

  private val shared = CegisBudget(
    maxCostUsd = fallbackBudget.sharedCostCapUsd,
    maxInputTokens = fallbackBudget.sharedInputTokenCap,
    maxOutputTokens = fallbackBudget.sharedOutputTokenCap
  )

  private def runPlan(
      req: SynthRequest,
      plan: List[(String, PromptStrategy)],
      history: List[AttemptRecord],
      lastReason: Option[String]
  ): IO[FallbackOutcome] = plan match
    case Nil =>
      finalizeFromList(
        req,
        history.reverse,
        lastReason.getOrElse("no model or prompt strategies available")
      )
    case (model, strat) :: rest =>
      val loop = new CegisLoop(
        provider,
        verifier,
        cache,
        tracker,
        perAttemptBudget,
        dafnyTimeoutSec,
        withHints,
        Some(shared)
      )
      loop.run(req.copy(model = model, strategy = strat)).flatMap: outcome =>
        outcome match
          case CegisOutcome.Aborted(reason, _, hist)
              if hist.records.isEmpty && hist.unconfirmed.isEmpty =>
            // A later strategy may cost less or have a verified cache hit.
            runPlan(req, rest, history, Some(reason.message))
          case _ =>
            val (cost, ins, outs) = outcomeCost(outcome)
            val rec = AttemptRecord(
              strat,
              model,
              outcome,
              cost,
              ins,
              outs,
              firstInPlan = lastReason.isEmpty
            )
            val next = rec :: history
            outcome match
              case v: CegisOutcome.Verified =>
                IO.pure(verifiedOutcome(rec, v, next.reverse))
              case CegisOutcome.Aborted(reason, _, _) =>
                runPlan(req, rest, next, Some(reason.message))

  private def verifiedOutcome(
      rec: AttemptRecord,
      verified: CegisOutcome.Verified,
      attempts: List[AttemptRecord]
  ): FallbackOutcome =
    FallbackOutcome.Verified(
      body = verified.body,
      fullCandidate = verified.fullCandidate,
      finalStrategy = rec.strategy,
      finalModel = rec.model,
      cegisIterations = verified.iterations,
      attempts = attempts
    )

  private def finalizeFromList(
      req: SynthRequest,
      attempts: List[AttemptRecord],
      reason: String
  ): IO[FallbackOutcome] =
    val (finalStrategy, finalModel) = attempts.lastOption match
      case Some(rec) => (PromptStrategy.displayName(rec.strategy), rec.model)
      case None      => ("none", "none")
    val body = SkeletonGenerator.fallbackBody(
      header = req.header,
      attempts = attempts.length,
      finalStrategy = finalStrategy,
      finalModel = finalModel,
      reason = reason
    )
    FileAssembly.splice(req.skeleton, req.header.name, body) match
      case Right(text) =>
        val outcome = FallbackOutcome.SkeletonOnly(body, text, reason, attempts)
        persistSkeleton(req, body, text).as(outcome)
      case Left(failure) =>
        val outcome = FallbackOutcome.SkeletonOnly(body, req.skeleton, reason, attempts)
        IO.consoleForIO.errorln(
          s"warning: fallback skeleton splice failed for '${req.header.name}': ${failure.message}; " +
            "persisting body without splicing into the skeleton"
        ) *> persistSkeleton(req, body, req.skeleton).as(outcome)

  private def persistSkeleton(
      req: SynthRequest,
      body: String,
      fullCandidate: String
  ): IO[Unit] =
    skeletonCache match
      case None => IO.unit
      case Some(c) =>
        val key = Cache.keyFor(req.header, req.model, req.temperature)
        val entry = CacheEntry(
          candidate = fullCandidate,
          body = body,
          usage = TokenUsage(0, 0),
          model = req.model,
          promptVersion = SynthPromptVersion,
          outcome = CacheOutcome.Skeleton
        )
        c.store(key, entry).attempt.flatMap:
          case Right(_) => IO.unit
          case Left(e) =>
            IO.consoleForIO.errorln(s"warning: skeleton cache write failed: ${e.getMessage}")

  private def outcomeCost(outcome: CegisOutcome): (Double, Long, Long) =
    val recs = outcome match
      case CegisOutcome.Verified(_, _, _, hist) => hist.records
      case CegisOutcome.Aborted(_, _, hist)     => hist.records
    val cost = recs.map(_.costUsd).sum
    val ins  = recs.map(_.usage.inputTokens.toLong).sum
    val outs = recs.map(_.usage.outputTokens.toLong).sum
    (cost, ins, outs)
