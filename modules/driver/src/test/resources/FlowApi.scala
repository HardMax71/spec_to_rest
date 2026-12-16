import vow.generated.flows.CheckoutFlow as Checkout
import vow.generated.flows.InstalmentsFlow as Instalments
import vow.generated.flows.PrintBatchFlow as F
import vow.generated.flows.PrintBatchFlowChecks as C
import vow.generated.flows.ReceivingFlow as R

import scala.collection.mutable
import scala.compiletime.testing.typeChecks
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
    import R.Inbound as I
    val job = R.Consignment("A").get
    def units(n: Int): R.Units =
      R.Units(n).get
    def id(key: String): R.Receipt =
      R.Receipt(key).get
    val journal    = I.Journal
    val start      = journal.event(id("start"), 0L, I.Event.DeskExpect(job, units(5)))
    val count      = journal.event(id("count"), 1L, I.Event.DockUnload(job, units(3)))
    val correction = journal.correct(id("fix"), 2L, I.Authority.Dock, id("count"), units(1))
    val entries = List(start, count, correction).foldLeft(journal.empty): (book, input) =>
      val (updated, step) = R.postInbound(book, R.State(), input).toOption.get
      assert(step.requests.isEmpty && step.next == R.State())
      updated
    val bad = journal.event(id("old"), 3L, I.Event.DockFinish(job, units(3)))
    assert(R.postInbound(entries, R.State(), bad).isLeft)
    val finish          = journal.event(id("done"), 3L, I.Event.DockFinish(job, units(4)))
    val (updated, step) = R.postInbound(entries, R.State(), finish).toOption.get
    assert(R.finished(step.next) && updated.revision == 4L)
    val released = R.Request.StockCredit(job, units(5))
    assert(step.requests == List(released))
    assert(R.postInbound(updated, step.next, finish).isLeft)
    assert(R.postInbound(entries, step.next, finish).isLeft && entries.revision == 3L)

  private def checkout(): Unit =
    assert(!typeChecks("""Checkout.Event.DeskSubmit("@Blue")"""))
    assert(!typeChecks("""Checkout.Event.ProofPaid(Checkout.Order("@Blue").get)"""))
    assert(!typeChecks("""Checkout.Link.ProofHeld(Checkout.Order("@Blue").get)"""))
    val order     = Checkout.Order("@Blue").get
    val other     = Checkout.Order("@Other").get
    val submitted = Checkout.Event.DeskSubmit(order)
    val start     = Checkout.decide(Checkout.State(), submitted).toOption.get
    assert(start.requests == List(
      Checkout.Request.WorkCharge(order),
      Checkout.Request.WorkHold(order)
    ))
    assert(start.next.sale.contains(Checkout.SaleState.Waiting(order)))
    assert(start.commitments == List(
      Checkout.Commitment.Payment(order),
      Checkout.Commitment.Stock(order)
    ))
    assert(Checkout.decide(start.next, Checkout.Event.BankPaid(other)) == Left(
      Checkout.Failure.OutsideFlow
    ))
    val paid = Checkout.Event.BankPaid(order)
    val held = Checkout.Event.DepotHeld(order)
    List(paid -> held, held -> paid).foreach: (first, last) =>
      val waiting = Checkout.decide(start.next, first).toOption.get
      assert(waiting.requests.isEmpty && waiting.commitments.size == 1)
      val dispatched = Checkout.decide(waiting.next, last).toOption.get
      assert(dispatched.requests == List(Checkout.Request.CourierDispatch(order)))
      assert(dispatched.commitments.isEmpty && Checkout.finished(dispatched.next))
    val first   = Instalments.Order("@First").get
    val deposit = Instalments.Event.DepositBillingCollect(first)
    assert(Instalments.allows(deposit))
    assert(!Instalments.allows(Instalments.Event.BalanceBillingCollect(first)))

  def main(args: Array[String]): Unit =
    checkout()
    receiving()
    vow.generated.flows.ReceivingFlowChecks.verify()
    vow.generated.flows.CheckoutFlowMigrationChecks.verify()
    vow.generated.flows.PaymentsFlowMigrationChecks.verify()
    vow.generated.flows.PrintBatchFlowMigrationChecks.verify()
    vow.generated.flows.VisitsFlowMigrationChecks.verify()
    vow.generated.flows.RoutingFlowChecks.verify()
    vow.generated.flows.RoutingFlowMigrationChecks.verify()
    vow.generated.flows.HistoryFlowChecks.verify()
    vow.generated.flows.InstalmentsFlowChecks.verify()
    vow.generated.flows.VisitsFlowChecks.verify()
    vow.generated.flows.PaymentsFlowChecks.verify()
    vow.generated.flows.CheckoutFlowChecks.verify()
    vow.generated.flows.AgentReleaseFlowChecks.verify()
    vow.generated.flows.RobotWarehouseFlowChecks.verify()
    assert(C.checkHost(() => new Fixture(false)) > 0)
    val invalid = Try(C.checkHost(() => new Fixture(true)))
    assert(invalid.failed.toOption.exists(_.getMessage.contains("Expected one winner")))
    assert(!typeChecks("F.Event.CoverDeskQueue"))
    assert(F.decide(F.State(), F.Event.DeskOpen, 1) == Left(
      F.Failure.BudgetExhausted
    ))
    val guard = F.Resource("Limit", Int.MaxValue, 0, 1)
    assert(guard.reserve(Int.MaxValue).isEmpty)
    assert(guard.reserve(-1).isEmpty)
