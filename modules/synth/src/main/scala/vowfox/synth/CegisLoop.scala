package vowfox.synth

import cats.effect.IO
import vowfox.ir.generated.VowfoxGenerated.classificationOperationName

final case class IterationRecord(
    iteration: Int,
    body: String,
    fullCandidate: String,
    errors: List[VerifierError],
    usage: TokenUsage,
    costUsd: Double,
    localCheck: Boolean = false
) derives CanEqual

final case class CegisHistory(
    records: List[IterationRecord],
    unconfirmed: Option[RequestEstimate] = None,
    localization: Option[AssertionSite] = None
) derives CanEqual:
  def add(r: IterationRecord): CegisHistory =
    copy(records = records :+ r)
  def lastBody: Option[String] =
    records.reverseIterator.find(r => !r.localCheck || r.errors.isEmpty).map(_.body)

object CegisHistory:
  val empty: CegisHistory = CegisHistory(Nil)

sealed trait CegisOutcome derives CanEqual:
  def history: CegisHistory

object CegisOutcome:
  final case class Verified(
      body: String,
      fullCandidate: String,
      iterations: Int,
      history: CegisHistory
  ) extends CegisOutcome

  final case class Aborted(
      reason: AbortReason,
      lastBody: Option[String],
      history: CegisHistory
  ) extends CegisOutcome

final class CegisLoop(
    provider: LlmProvider,
    verifier: DafnyVerifier,
    cache: Option[Cache],
    tracker: Tracker,
    budget: CegisBudget,
    dafnyTimeoutSec: Int = 60,
    withHints: Boolean = false,
    sharedBudget: Option[CegisBudget] = None
):

  def run(req: SynthRequest): IO[CegisOutcome] =
    val key = Cache.keyFor(req.header, req.model, req.temperature)
    cacheLookup(key).flatMap:
      case Some(entry) => onCacheHit(req, entry)
      case None        => iterate(req, key, 1, CegisHistory.empty, None)

  private def cacheLookup(key: CacheKey): IO[Option[CacheEntry]] =
    cache match
      case Some(c) => c.lookup(key)
      case None    => IO.pure(None)

  private def onCacheHit(req: SynthRequest, entry: CacheEntry): IO[CegisOutcome] =
    val name = req.header.name
    if entry.outcome != CacheOutcome.Verified then
      abort(AbortReason.CachedBodyRejected(name, "unverified cache entry"), CegisHistory.empty)
    else
      val helpers = ResponseParser.helperSection(entry.candidate, name)
      FileAssembly.splice(req.skeleton, name, entry.body, helpers) match
        case Left(failure) =>
          abort(AbortReason.SpliceFailed(failure.message, 0), CegisHistory.empty)
        case Right(source) =>
          verifier.verify(source, dafnyTimeoutSec).flatMap:
            case Left(msg) => abort(AbortReason.VerifierBackendFailure(msg, 0), CegisHistory.empty)
            case Right(run) =>
              val errors  = run.implementationErrors(req.skeleton, Set(name))
              val usage   = TokenUsage(0, 0)
              val record  = IterationRecord(0, entry.body, source, errors, usage, 0.0)
              val history = CegisHistory(List(record))
              errors match
                case error :: _ =>
                  abort(AbortReason.CachedBodyRejected(name, run.diagnostic(error)), history)
                case Nil =>
                  tracker.record(CallRecord(name, entry.model, usage, Some(0.0), cached = true))
                    .as(CegisOutcome.Verified(entry.body, source, 0, history))

  private def iterate(
      req: SynthRequest,
      key: CacheKey,
      i: Int,
      history: CegisHistory,
      prevError: Option[VerifierError]
  ): IO[CegisOutcome] =
    if i > budget.maxIterations then
      abort(AbortReason.BudgetExhausted(BudgetKind.MaxIterations), history)
    else
      val prompt = i match
        case 1 =>
          PromptBuilder.initial(req.classification, req.header, req.skeleton, req.strategy)
        case _ =>
          (history.lastBody, prevError) match
            case (Some(prev), Some(err)) =>
              PromptBuilder.repair(
                req.classification,
                req.header,
                req.skeleton,
                prev,
                err,
                withHints
              )
            case _ =>
              PromptBuilder.initial(req.classification, req.header, req.skeleton, req.strategy)
      val llmReq = LlmRequest(
        system = prompt.system,
        userMessage = prompt.user,
        model = req.model,
        maxTokens = req.maxTokens,
        temperature = req.temperature
      )
      val name = req.header.name
      reserve(llmReq, name, history).flatMap:
        case Left(reason) => abort(reason, history)
        case Right((index, estimate)) =>
          def unconfirmed(reason: AbortReason) =
            abort(reason, history.copy(unconfirmed = Some(estimate)))

          provider.complete(llmReq).flatMap:
            case Left(err) => unconfirmed(AbortReason.ProviderFailed(err, i))
            case Right(resp) =>
              if resp.usage.inputTokens < 0 || resp.usage.outputTokens < 0 then
                unconfirmed(AbortReason.InvalidRequestBound)
              else
                val price = Pricing.cost(resp.usage, resp.model)
                tracker.settle(index, resp, price) *> (price match
                  case None       => unconfirmed(AbortReason.UnpricedModel(resp.model))
                  case Some(cost) => afterLlm(req, key, i, history, resp, cost)
                )

  private def reserve(
      request: LlmRequest,
      name: String,
      history: CegisHistory
  ): IO[Either[AbortReason, (Int, RequestEstimate)]] =
    Pricing.estimate(request) match
      case Left(reason) => IO.pure(Left(reason))
      case Right(estimate) =>
        val prior = history.records
        budget.check(
          estimate,
          prior.map(_.usage.inputTokens.toLong).sum,
          prior.map(_.usage.outputTokens.toLong).sum,
          prior.map(r => BigDecimal(r.costUsd)).sum
        ) match
          case Some(reason) => IO.pure(Left(reason))
          case None =>
            tracker.reserve(name, request.model, estimate, sharedBudget).map(_.map(i =>
              (i, estimate)
            ))

  private def afterLlm(
      req: SynthRequest,
      key: CacheKey,
      i: Int,
      history: CegisHistory,
      resp: LlmResponse,
      cost: Double
  ): IO[CegisOutcome] =
    val opName = classificationOperationName(req.classification)
    val parsed =
      for
        block <- ResponseParser.extractCodeBlock(resp.text)
        body  <- ResponseParser.extractMethodBody(block, opName)
      yield (block, body)
    parsed match
      case Left(perr) =>
        malformedRetry(req, key, i, history, resp, cost, perr.message)
      case Right((block, body)) =>
        DiffChecker.check(req.header, block) match
          case Left(diff) =>
            malformedRetry(
              req,
              key,
              i,
              history,
              resp,
              cost,
              s"${diff.message}\n${diff.diff}".strip
            )
          case Right(()) =>
            verifyAndContinue(req, key, i, history, resp, block, body, cost)

  // A malformed or contract-editing response is a counterexample like any
  // verifier failure: feed it back instead of aborting the run, and let the
  // repeated-error threshold stop a model that keeps missing the shape. At
  // temperature 1.0 a single bad-shaped reply is common noise, and an abort
  // here used to throw away every iteration of proof progress before it.
  private def malformedRetry(
      req: SynthRequest,
      key: CacheKey,
      i: Int,
      history: CegisHistory,
      resp: LlmResponse,
      cost: Double,
      message: String
  ): IO[CegisOutcome] =
    val err = VerifierError(
      category = "malformed_response",
      message = s"the previous response was rejected before verification: $message. " +
        "Reply with one fenced Dafny code block containing the complete " +
        s"method '${classificationOperationName(req.classification)}' with its contracts unchanged."
    )
    val record =
      IterationRecord(i, history.lastBody.getOrElse(""), "", List(err), resp.usage, cost)
    val nextHistory = history.add(record)
    repeatedErrorCheck(nextHistory, List(err)) match
      case Some(reason) =>
        IO.pure(CegisOutcome.Aborted(reason, history.lastBody, nextHistory): CegisOutcome)
      case None =>
        // With no real prior body the repair prompt would wrap an empty
        // attempt; a fresh initial-prompt sample converges better.
        val nextError = if history.lastBody.exists(_.nonEmpty) then Some(err) else None
        iterate(req, key, i + 1, nextHistory, nextError)

  private def verifyAndContinue(
      req: SynthRequest,
      key: CacheKey,
      i: Int,
      history: CegisHistory,
      resp: LlmResponse,
      block: String,
      body: String,
      cost: Double
  ): IO[CegisOutcome] =
    FileAssembly.splice(
      req.skeleton,
      classificationOperationName(req.classification),
      body,
      ResponseParser.helperSection(block, classificationOperationName(req.classification))
    ) match
      case Left(failure) =>
        abort(
          AbortReason.SpliceFailed(failure.message, i),
          history.add(IterationRecord(i, body, block, Nil, resp.usage, cost))
        )
      case Right(fullDfy) =>
        verifier.verify(fullDfy, dafnyTimeoutSec).flatMap:
          case Left(backendErr) =>
            abort(
              AbortReason.VerifierBackendFailure(backendErr, i),
              history.add(IterationRecord(i, body, fullDfy, Nil, resp.usage, cost))
            )
          case Right(run) =>
            val errors      = run.implementationErrors(req.skeleton, Set(req.header.name))
            val record      = IterationRecord(i, body, fullDfy, errors, resp.usage, cost)
            val nextHistory = history.add(record)
            if errors.isEmpty then
              cacheStore(key, block, body, resp).as(
                CegisOutcome.Verified(body, fullDfy, i, nextHistory): CegisOutcome
              )
            else
              repeatedErrorCheck(nextHistory, errors) match
                case Some(reason) =>
                  IO.pure(CegisOutcome.Aborted(reason, Some(body), nextHistory): CegisOutcome)
                case None =>
                  val repair = Option.when(
                    withHints && history.localization.isEmpty && i + 1 < budget.maxIterations
                  )(
                    AssertionRepair.propose(req.header.name, block, record, run)
                  ).flatten
                  repair match
                    case None       => iterate(req, key, i + 1, nextHistory, errors.headOption)
                    case Some(edit) => tryAssertion(req, key, resp, edit, record, nextHistory)

  // A local check spends one iteration. Reserve a further iteration so a
  // rejected edit can use the original diagnostic and the normal repair path.
  private def tryAssertion(
      req: SynthRequest,
      key: CacheKey,
      response: LlmResponse,
      edit: AssertionRepair.Proposal,
      previous: IterationRecord,
      history: CegisHistory
  ): IO[CegisOutcome] =
    val name    = req.header.name
    val helpers = ResponseParser.helperSection(edit.block, name)
    val source  = FileAssembly.splice(req.skeleton, name, edit.body, helpers)
    if !source.contains(edit.source) || DiffChecker.check(req.header, edit.block).isLeft then
      iterate(req, key, previous.iteration + 1, history, previous.errors.headOption)
    else
      val step = previous.iteration + 1
      def record(errors: List[VerifierError]): CegisHistory =
        val local = IterationRecord(
          step,
          edit.body,
          edit.source,
          errors,
          TokenUsage(0, 0),
          0.0,
          localCheck = true
        )
        history.add(local).copy(localization = Some(edit.site.copy(verified = errors.isEmpty)))
      verifier.verify(edit.source, dafnyTimeoutSec).flatMap:
        case Left(message) =>
          val failure = AbortReason.VerifierBackendFailure(message, step)
          abort(failure, record(List(VerifierError("verification_failure", message))))
        case Right(result) =>
          val errors   = result.implementationErrors(req.skeleton, Set(name))
          val evidence = record(errors)
          if errors.isEmpty then
            cacheStore(key, edit.block, edit.body, response).as(CegisOutcome.Verified(
              edit.body,
              edit.source,
              step,
              evidence
            ))
          else iterate(req, key, step + 1, evidence, previous.errors.headOption)

  private def cacheStore(
      key: CacheKey,
      block: String,
      body: String,
      resp: LlmResponse
  ): IO[Unit] =
    cache match
      case None => IO.unit
      case Some(c) =>
        val entry = CacheEntry(block, body, resp.usage, resp.model, SynthPromptVersion)
        c.store(key, entry).attempt.flatMap:
          case Right(_) => IO.unit
          case Left(e) =>
            IO.consoleForIO.errorln(s"warning: cache write failed: ${e.getMessage}")

  private def abort(reason: AbortReason, history: CegisHistory): IO[CegisOutcome] =
    IO.pure(CegisOutcome.Aborted(reason, history.lastBody, history))

  private def repeatedErrorCheck(
      history: CegisHistory,
      currentErrors: List[VerifierError]
  ): Option[AbortReason] =
    currentErrors.headOption.flatMap: head =>
      val recent = history.records.filterNot(_.localCheck).takeRight(budget.repeatedErrorThreshold)
      val sameSignature =
        recent.flatMap(_.errors.headOption).count(e => sameError(e, head))
      if sameSignature >= budget.repeatedErrorThreshold then
        Some(AbortReason.StuckOnSameError(head, sameSignature))
      else None

  private def sameError(a: VerifierError, b: VerifierError): Boolean =
    a.category == b.category && a.line == b.line
