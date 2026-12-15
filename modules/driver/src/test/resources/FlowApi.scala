import vow.generated.flows.ReceivingFlow as R
import vow.generated.flows.PrintBatchFlow as F
import vow.generated.flows.PrintBatchFlowChecks as C

import scala.collection.mutable
import scala.util.Try

object FlowApi:
  final private class Fixture(ignoreCapacity: Boolean) extends C.Probe:
    private val cases    = mutable.Map.empty[String, C.View]
    private val accepted = mutable.LinkedHashMap.empty[(String, String), C.Post]
    private val used     = mutable.Map.empty[String, Int]

    def read(key: String): C.View =
      cases.getOrElse(key, C.View(0L, F.State(), Nil))

    def restart(): Unit =
      val history = accepted.values.toList
      val saved   = cases.toMap
      cases.clear()
      accepted.clear()
      used.clear()
      history.foreach(post => assert(submit(post) == C.Result.Accepted))
      assert(cases.toMap == saved)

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

  private def receiving(): Unit =
    import R.P_Inbound as I
    val job = I.Consignment("A").get
    def units(n: Int): I.Units =
      I.Units(n).get
    def id(key: String): I.Receipt =
      I.Receipt(key).get
    val journal    = I.Journal
    val start      = journal.event(id("start"), 0L, I.Event.Desk_Expect(job, units(5)))
    val count      = journal.event(id("count"), 1L, I.Event.Dock_Unload(job, units(3)))
    val correction = journal.correct(id("fix"), 2L, I.Authority.Dock, id("count"), units(1))
    val entries = List(start, count, correction).foldLeft(journal.empty): (book, input) =>
      val (updated, step) = R.post_Inbound(book, R.State(), input).toOption.get
      assert(step.requests.isEmpty && step.next == R.State())
      updated
    val bad = journal.event(id("old"), 3L, I.Event.Dock_Finish(job, units(3)))
    assert(R.post_Inbound(entries, R.State(), bad).isLeft)
    val finish          = journal.event(id("done"), 3L, I.Event.Dock_Finish(job, units(4)))
    val (updated, step) = R.post_Inbound(entries, R.State(), finish).toOption.get
    assert(R.finished(step.next) && updated.revision == 4L)
    val released = R.P_Inventory.Request.Stock_Credit(
      R.P_Inventory.Consignment("A").get,
      R.P_Inventory.Units(5).get
    )
    assert(step.requests == List(R.Request.From_Inventory(released)))
    assert(R.post_Inbound(updated, step.next, finish).isLeft)
    assert(R.post_Inbound(entries, step.next, finish).isLeft && entries.revision == 3L)

  def main(args: Array[String]): Unit =
    receiving()
    vow.generated.flows.ReceivingFlowChecks.verify()
    vow.generated.flows.CheckoutFlowMigrationChecks.verify()
    vow.generated.flows.PaymentsFlowMigrationChecks.verify()
    vow.generated.flows.PrintBatchFlowMigrationChecks.verify()
    vow.generated.flows.VisitsFlowMigrationChecks.verify()
    vow.generated.flows.HistoryFlowChecks.verify()
    vow.generated.flows.InstalmentsFlowChecks.verify()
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
