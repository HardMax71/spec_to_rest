package vowfox.synth

final case class CegisBudget(
    maxIterations: Int = 8,
    maxInputTokens: Long = 100_000L,
    maxOutputTokens: Long = 50_000L,
    maxCostUsd: Double = 1.00,
    repeatedErrorThreshold: Int = 3
) derives CanEqual:
  private[synth] def check(
      estimate: RequestEstimate,
      spentInput: Long,
      spentOutput: Long,
      spentUsd: BigDecimal
  ): Option[AbortReason] =
    if !maxCostUsd.isFinite || maxCostUsd < 0 then Some(AbortReason.InvalidRequestBound)
    else if spentInput + estimate.usage.inputTokens > maxInputTokens then
      Some(AbortReason.BudgetExhausted(BudgetKind.InputTokens))
    else if spentOutput + estimate.usage.outputTokens > maxOutputTokens then
      Some(AbortReason.BudgetExhausted(BudgetKind.OutputTokens))
    else if spentUsd + BigDecimal(estimate.costUsd) > BigDecimal(maxCostUsd) then
      Some(AbortReason.BudgetExhausted(BudgetKind.Cost))
    else None

final case class RequestEstimate(usage: TokenUsage, costUsd: Double) derives CanEqual

object CegisBudget:
  val Default: CegisBudget = CegisBudget()

enum BudgetKind derives CanEqual:
  case MaxIterations, InputTokens, OutputTokens, Cost

sealed trait AbortReason derives CanEqual:
  def message: String

object AbortReason:

  final case class UnpricedModel(model: String) extends AbortReason:
    def message: String =
      s"no local price for '$model', cannot enforce the cost cap"

  case object InvalidRequestBound extends AbortReason:
    def message: String =
      "expected a finite cost cap, a positive token limit and nonnegative provider usage"

  final case class BudgetExhausted(kind: BudgetKind) extends AbortReason:
    def message: String =
      s"budget exhausted: $kind"

  final case class StuckOnSameError(error: VerifierError, repeats: Int) extends AbortReason:
    def message: String =
      val where = error.line.fold("unknown line")(l => s"line $l")
      s"verifier reported the same ${error.category} error ${repeats}× in a row at $where"

  final case class CachedBodyRejected(name: String, detail: String) extends AbortReason:
    def message: String =
      s"cached body for '$name' did not verify: $detail. Rebuild the entry with synth accept or use a fresh cache."

  final case class ProviderFailed(error: ProviderError, atIteration: Int) extends AbortReason:
    def message: String =
      s"provider error at iteration $atIteration: ${error.message}"

  final case class ResponseUnparseable(error: ParseError, atIteration: Int) extends AbortReason:
    def message: String =
      s"unparseable LLM response at iteration $atIteration: ${error.message}"

  final case class DiffViolation(error: vowfox.synth.DiffViolation, atIteration: Int)
      extends AbortReason:
    def message: String =
      s"diff-check rejected at iteration $atIteration: ${error.message}"

  final case class VerifierBackendFailure(message0: String, atIteration: Int) extends AbortReason:
    def message: String =
      s"dafny backend failure at iteration $atIteration: $message0"

  final case class SpliceFailed(message0: String, atIteration: Int) extends AbortReason:
    def message: String =
      s"failed to splice body at iteration $atIteration: $message0"
