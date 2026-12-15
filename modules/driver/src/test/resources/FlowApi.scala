import vow.generated.flows.PrintBatchFlow as F
import vow.generated.flows.PrintBatchFlowChecks as C

import scala.collection.mutable
import scala.util.Try

object FlowApi:
  final private class Fixture(ignoreCapacity: Boolean) extends C.Probe:
    private val cases    = mutable.Map.empty[String, C.View]
    private val accepted = mutable.Map.empty[(String, String), C.Post]
    private val used     = mutable.Map.empty[String, Int]

    def read(key: String): C.View =
      cases.getOrElse(key, C.View(0L, F.State(), Nil))

    def restart(): Unit =
      ()

    def close(): Unit =
      ()

    def loseReply(post: C.Post): Unit =
      val _ = submit(post)

    def race(a: C.Post, b: C.Post): (C.Result, C.Result) =
      val right = submit(b)
      submit(a) -> right

    def submit(post: C.Post): C.Result =
      val key   = post.key -> post.id
      val prior = read(post.key)
      accepted.get(key) match
        case Some(saved) if saved == post            => C.Result.Duplicate
        case Some(_)                                 => C.Result.Refused
        case None if post.revision != prior.revision => C.Result.Refused
        case None =>
          F.decide(prior.state, post.input) match
            case Left(_) => C.Result.Refused
            case Right(change) =>
              val reservations = change.reserve(Map("Press" -> used.getOrElse("Press", 0)))
              if !ignoreCapacity && reservations.isEmpty then C.Result.Refused
              else
                val work = change.requests.zipWithIndex.map((r, i) => C.Work(post.id, i + 1, r))
                cases(post.key) = C.View(prior.revision + 1, change.next, prior.work ++ work)
                accepted(key) = post
                reservations.foreach(used.addAll)
                C.Result.Accepted

  def main(args: Array[String]): Unit =
    vow.generated.flows.CheckoutFlowMigrationChecks.verify()
    vow.generated.flows.PaymentsFlowMigrationChecks.verify()
    vow.generated.flows.PrintBatchFlowMigrationChecks.verify()
    vow.generated.flows.VisitsFlowMigrationChecks.verify()
    vow.generated.flows.HistoryFlowChecks.verify()
    vow.generated.flows.VisitsFlowChecks.verify()
    vow.generated.flows.PaymentsFlowChecks.verify()
    vow.generated.flows.CheckoutFlowChecks.verify()
    assert(C.checkHost(() => new Fixture(false)) > 0)
    val invalid = Try(C.checkHost(() => new Fixture(true)))
    assert(invalid.failed.toOption.exists(_.getMessage.contains("Expected one winner")))
    assert(F.decide(F.State(), F.Event.To_Cover(F.P_Cover.Event.Desk_Queue)) == Left(
      F.Failure.OutsideFlow
    ))
    assert(F.decide(F.State(), F.Event.To_Slot(F.P_Slot.Event.Desk_Open), 1) == Left(
      F.Failure.BudgetExhausted
    ))
    val guard = F.Resource("Limit", Int.MaxValue, 0, 1)
    assert(guard.reserve(Int.MaxValue).isEmpty)
    assert(guard.reserve(-1).isEmpty)
