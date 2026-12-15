import vow.generated.Shop.Returns.RefundDecision.Cents
import vow.generated.Shop.Returns.RefundDecision.Decision
import vow.generated.Shop.Returns.RefundDecision.Event
import vow.generated.Shop.Returns.RefundDecision.State
import vow.generated.Shop.Returns.RefundDecision.decide

object RefundDemo:
  def main(args: Array[String]): Unit =
    val atLimit = Cents(5000).map: limit =>
      val pending = State.Pending(limit, limit)
      val result  = decide(Some(pending), Event.Inspector_Passed)
      assert(result == Decision.Commit(State.Review(limit), Nil))
      result

    assert(atLimit.isDefined)
    atLimit.foreach(println)
