package vowfox.synth

import cats.effect.IO
import cats.effect.kernel.Ref

final case class CallRecord(
    operationName: String,
    model: String,
    usage: TokenUsage,
    costUsd: Double,
    cached: Boolean,
    estimate: Option[RequestEstimate] = None,
    unconfirmed: Boolean = false
):
  def chargedUsage: TokenUsage =
    if unconfirmed then estimate.fold(usage)(_.usage) else usage

final case class CostSummary(
    operations: Int,
    inputTokens: Long,
    outputTokens: Long,
    totalUsd: Double,
    cachedHits: Int,
    estimatedUsd: Double,
    unconfirmedUsd: Double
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
        cap.check(
          estimate,
          rs.map(_.chargedUsage.inputTokens.toLong).sum,
          rs.map(_.chargedUsage.outputTokens.toLong).sum,
          rs.map(r => BigDecimal(r.costUsd)).sum
        )
      rejected match
        case Some(reason) => (rs, Left(reason))
        case None =>
          val pending = CallRecord(
            operation,
            model,
            TokenUsage(0, 0),
            estimate.costUsd,
            cached = false,
            estimate = Some(estimate),
            unconfirmed = true
          )
          (rs :+ pending, Right(rs.size))

  private[synth] def settle(index: Int, response: LlmResponse, cost: Double): IO[Unit] =
    records.update: rs =>
      rs.updated(
        index,
        rs(index).copy(
          model = response.model,
          usage = response.usage,
          costUsd = cost,
          unconfirmed = false
        )
      )

  def all: IO[List[CallRecord]] = records.get.map(_.toList)

  def summary: IO[CostSummary] =
    records.get.map: rs =>
      CostSummary(
        operations = rs.size,
        inputTokens = rs.map(_.usage.inputTokens.toLong).sum,
        outputTokens = rs.map(_.usage.outputTokens.toLong).sum,
        totalUsd = rs.map(_.costUsd).sum,
        cachedHits = rs.count(_.cached),
        estimatedUsd = rs.flatMap(_.estimate).map(_.costUsd).sum,
        unconfirmedUsd = rs.filter(_.unconfirmed).map(_.costUsd).sum
      )

object Tracker:
  def empty: IO[Tracker] = Ref.of[IO, Vector[CallRecord]](Vector.empty).map(new Tracker(_))
