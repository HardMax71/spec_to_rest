package vowfox.synth

import cats.effect.IO
import cats.effect.kernel.Ref

final case class CallRecord(
    operationName: String,
    model: String,
    usage: TokenUsage,
    costUsd: Option[Double],
    cached: Boolean,
    estimate: Option[RequestEstimate] = None,
    unconfirmed: Boolean = false
):
  def chargedUsd: Option[Double] =
    if unconfirmed then estimate.map(_.costUsd) else costUsd

  def chargedUsage: TokenUsage =
    if unconfirmed then estimate.fold(usage)(_.usage) else usage

final case class CostSummary(
    operations: Int,
    inputTokens: Long,
    outputTokens: Long,
    totalUsd: Double,
    cachedHits: Int,
    estimatedUsd: Double,
    unconfirmedUsd: Double,
    unpricedCalls: Int
)

final class Tracker private (records: Ref[IO, Vector[CallRecord]]):
  def record(r: CallRecord): IO[Unit] =
    records.update(_ :+ r)

  // Reserve atomically across fallback attempts and all operations in verify-all.
  // If a provider fails without reporting usage, keep the full reservation.
  private[synth] def reserve(
      operation: String,
      model: String,
      estimate: RequestEstimate,
      shared: Option[CegisBudget]
  ): IO[Either[AbortReason, Int]] =
    records.modify: rs =>
      val rejected = shared.flatMap: cap =>
        rs.find(_.costUsd.isEmpty).map(r => AbortReason.UnpricedModel(r.model)).orElse:
          cap.check(
            estimate,
            rs.map(_.chargedUsage.inputTokens.toLong).sum,
            rs.map(_.chargedUsage.outputTokens.toLong).sum,
            rs.flatMap(_.costUsd).map(BigDecimal(_)).sum
          )
      rejected match
        case Some(reason) => (rs, Left(reason))
        case None =>
          val pending = CallRecord(
            operation,
            model,
            TokenUsage(0, 0),
            Some(estimate.costUsd),
            cached = false,
            estimate = Some(estimate),
            unconfirmed = true
          )
          (rs :+ pending, Right(rs.size))

  private[synth] def settle(index: Int, response: LlmResponse, cost: Option[Double]): IO[Unit] =
    records.update: rs =>
      rs.updated(
        index,
        rs(index).copy(
          model = response.model,
          usage = response.usage,
          costUsd = cost,
          unconfirmed = cost.isEmpty
        )
      )

  def all: IO[List[CallRecord]] =
    records.get.map(_.toList)

  def summary: IO[CostSummary] =
    records.get.map: rs =>
      CostSummary(
        operations = rs.size,
        inputTokens = rs.map(_.usage.inputTokens.toLong).sum,
        outputTokens = rs.map(_.usage.outputTokens.toLong).sum,
        totalUsd = rs.flatMap(_.chargedUsd).sum,
        cachedHits = rs.count(_.cached),
        estimatedUsd = rs.flatMap(_.estimate).map(_.costUsd).sum,
        unconfirmedUsd = rs.filter(_.unconfirmed).flatMap(_.chargedUsd).sum,
        unpricedCalls = rs.count(_.costUsd.isEmpty)
      )

object Tracker:
  def empty: IO[Tracker] =
    Ref.of[IO, Vector[CallRecord]](Vector.empty).map(new Tracker(_))
