import vow.generated.Print.Jobs.PrintRunDecision as Current
import vow.generated.Print.Jobs.PrintRunMigrationV1ToV2 as Upgrade

import Upgrade.Previous

object PrintDemo:
  def main(args: Array[String]): Unit =
    val result =
      for
        open    <- Previous.EntryId("start")
        count   <- Previous.EntryId("batch")
        job     <- Previous.Job("book")
        planned <- Previous.Copies(12)
        left    <- Previous.Copies(8)
        old <- Previous.Journal.restore(List(
                 Previous.Journal.event(open, 0, Previous.Event.Desk_Start(job, planned)),
                 Previous.Journal.event(count, 1, Previous.Event.Press_Count(job, left))
               )).toOption
        book   <- Upgrade.journal(old)
        batch  <- Current.EntryId("batch")
        edit   <- Current.EntryId("recount")
        amount <- Current.Copies(2)
        changed <- book.append(Current.Journal.correct(
                     edit,
                     2,
                     Current.Authority.Press,
                     batch,
                     amount
                   )).toOption
        restored  <- Current.Journal.restore(changed.entries.map(_.post)).toOption
        state     <- restored.state
        reference <- Current.Job("book")
        original  <- Current.Copies(12)
        balance   <- Current.Copies(10)
      yield
        assert(book.credits.get(batch).contains(4))
        assert(restored.credits.get(batch).contains(2))
        assert(restored.entries.take(2) == book.entries)
        assert(restored.revision == 3)
        assert(state == Current.State.Printing(balance, reference, original))
        assert(restored.entries.forall(_.requests.isEmpty))
        state
    assert(result.isDefined)
    result.foreach(println)
