package vowfox.synth

final case class ModelPricing(
    model: String,
    inputUsdPerMTok: Double,
    outputUsdPerMTok: Double,
    provider: String
)

object Pricing:

  val table: List[ModelPricing] = List(
    ModelPricing("claude-opus-4-7", 5.00, 25.00, "anthropic"),
    ModelPricing("claude-opus-4-6", 5.00, 25.00, "anthropic"),
    ModelPricing("claude-sonnet-4-6", 3.00, 15.00, "anthropic"),
    ModelPricing("claude-sonnet-4-5", 3.00, 15.00, "anthropic"),
    ModelPricing("claude-haiku-4-5", 1.00, 5.00, "anthropic"),
    ModelPricing("gpt-4o", 2.50, 10.00, "openai"),
    ModelPricing("gpt-4o-mini", 0.15, 0.60, "openai"),
    ModelPricing("gpt-4-turbo", 10.00, 30.00, "openai"),
    ModelPricing("gpt-4.1", 2.00, 8.00, "openai"),
    ModelPricing("gpt-4.1-mini", 0.40, 1.60, "openai"),
    ModelPricing("gpt-5", 1.25, 10.00, "openai"),
    ModelPricing("gpt-5-mini", 0.25, 2.00, "openai"),
    ModelPricing("gpt-5.1", 1.25, 10.00, "openai"),
    ModelPricing("gpt-5.2", 1.75, 14.00, "openai")
  )

  // Only strip a snapshot date. A new tier such as "-pro" can have its own rate.
  def forModel(model: String): Option[ModelPricing] =
    val base = model.replaceFirst("-(?:[0-9]{8}|[0-9]{4}-[0-9]{2}-[0-9]{2})$", "")
    table.find(_.model == base)

  def cost(usage: TokenUsage, model: String): Option[Double] =
    forModel(model).map: p =>
      ((BigDecimal(p.inputUsdPerMTok) * usage.inputTokens +
        BigDecimal(p.outputUsdPerMTok) * usage.outputTokens) / 1_000_000).toDouble

  def estimate(req: LlmRequest): Either[AbortReason, RequestEstimate] =
    // Plain text prompts only. Reserve one token per UTF-8 byte plus message framing.
    val input = List(req.system, req.userMessage).map(
      _.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong
    ).sum + 1024L
    if input > Int.MaxValue || req.maxTokens <= 0 then Left(AbortReason.InvalidRequestBound)
    else
      val usage = TokenUsage(input.toInt, req.maxTokens)
      cost(usage, req.model).toRight(AbortReason.UnpricedModel(req.model)).map(RequestEstimate(
        usage,
        _
      ))

  def costOrZero(usage: TokenUsage, model: String): Double =
    cost(usage, model).getOrElse(0.0)
