import vow.generated.Freight.Desk.QuoteDecision.Cents
import vow.generated.Freight.Desk.QuoteDecision.Decision
import vow.generated.Freight.Desk.QuoteDecision.Event
import vow.generated.Freight.Desk.QuoteDecision.Places
import vow.generated.Freight.Desk.QuoteDecision.Request
import vow.generated.Freight.Desk.QuoteDecision.Revision
import vow.generated.Freight.Desk.QuoteDecision.State
import vow.generated.Freight.Desk.QuoteDecision.decide

object QuoteDemo:
  def main(args: Array[String]): Unit =
    val decisions =
      for
        places     <- Places(2)
        price      <- Cents(12500)
        revision   <- Revision(1)
        mismatched <- Revision(2)
      yield
        val pending  = State.Waiting(places, price, revision)
        val review   = State.Review(places, price, revision)
        val checking = State.Checking(places, price, revision)
        val refusal  = Decision.Reject("NotApplicable")
        val timeout  = decide(Some(pending), Event.Clock_Timeout)
        val late     = decide(Some(checking), Event.Carrier_Accepted(revision))
        val sent     = Decision.Commit(State.Sent(price), List(Request.Customer_Quote(price, revision)))

        assert(Places(0).isEmpty)
        assert(decide(None, Event.Desk_Open(places, price)) == Decision.Commit(review, Nil))
        assert(decide(Some(review), Event.Desk_Approve(revision)) == refusal)
        assert(timeout == Decision.Commit(checking, List(Request.Booking_Trace(revision))))
        assert(decide(Some(checking), Event.Carrier_Accepted(mismatched)) == refusal)
        assert(late == sent)
        late

    assert(decisions.isDefined)
    decisions.foreach(println)
