import vow.generated.Library.Loans.LoanDecision as Current
import vow.generated.Library.Loans.LoanMigrationV1ToV2 as Upgrade
import vow.generated.Library.Loans.LoanMigrationV1ToV2.Previous

object LoanDemo:
  def main(args: Array[String]): Unit =
    assert(Previous.Days(45).isEmpty)
    val result =
      for
        id      <- Previous.LoanId("L17")
        book    <- Previous.BookId("B12")
        days    <- Previous.Days(14)
        key     <- Upgrade.key(id)
        state   <- Upgrade.state(Previous.State.Borrowed(book, days))
        event   <- Upgrade.event(Previous.Event.Desk_Return(book))
        pending <- Upgrade.request(Previous.Request.Shelf_Store(book))
        copy    <- Current.BookId("B12")
        other   <- Current.BookId("B13")
        period  <- Current.Days(14)
        count   <- Current.Renewals(0)
        longer  <- Current.Days(45)
        once    <- Current.Renewals(1)
      yield
        assert(key == "L17")
        assert(state == Current.State.Active(period, copy, count))
        assert(pending == Current.Request.Inventory_Restock(copy))
        val wrong = Current.decide(Some(state), Current.Event.Desk_CheckIn(other))
        assert(wrong == Current.Decision.Reject("OutOfOrder"))
        val renewed = Current.decide(Some(state), Current.Event.Desk_Renew(longer))
        assert(renewed == Current.Decision.Commit(Current.State.Active(longer, copy, once), Nil))
        val returned = Current.decide(Some(state), event)
        assert(returned == Current.Decision.Commit(Current.State.Closed, List(pending)))
        returned

    assert(result.isDefined)
    result.foreach(println)
