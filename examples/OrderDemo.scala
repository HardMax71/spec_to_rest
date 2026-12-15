import vow.generated.Factory.Drawing.OrderDecision.Decision
import vow.generated.Factory.Drawing.OrderDecision.DrawingId
import vow.generated.Factory.Drawing.OrderDecision.Event
import vow.generated.Factory.Drawing.OrderDecision.Request
import vow.generated.Factory.Drawing.OrderDecision.Revision
import vow.generated.Factory.Drawing.OrderDecision.State
import vow.generated.Factory.Drawing.OrderDecision.decide

object OrderDemo:
  def main(args: Array[String]): Unit =
    val release =
      for
        drawing  <- DrawingId("A12")
        other    <- DrawingId("B12")
        revision <- Revision(3)
      yield
        val pending = Some(State.Awaiting(drawing, revision))
        val wrong   = decide(pending, Event.Supervisor_Release(other, revision))
        assert(wrong == Decision.Reject("WrongDrawing"))
        val result = decide(pending, Event.Supervisor_Release(drawing, revision))
        assert(result == Decision.Commit(
          State.Queued,
          List(Request.Machine_Queue(drawing, revision))
        ))
        result

    assert(release.isDefined)
    release.foreach(println)
