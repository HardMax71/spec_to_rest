package vow.driver

import cats.effect.IO
import cats.syntax.all.*
import munit.CatsEffectSuite

import java.nio.file.Files
import java.nio.file.Path

class StoreTest extends CatsEffectSuite:
  private val source = "examples/checkout/shop.flow"
  private val start  = "Sale.Desk.Submit(order=@Blue)"
  private val paid   = "Payment.Bank.Paid(order=@Blue)"
  private val stock  = "Stock.Depot.Held(order=@Blue)"

  private def run(path: Path, cmd: String, args: String*): IO[Response] =
    Main.execute(List(cmd, source, path.toString) ++ args)

  private def post(path: Path, id: String, at: Int, event: String): IO[Response] =
    run(path, "post", "--at", at.toString, "--id", id, event)

  private def check(response: Response, text: String): Unit =
    assert(response.text.contains(text), response)

  private def opened(body: Path => IO[Unit]): IO[Unit] =
    Samples.scratch.use: dir =>
      val path = dir.resolve("checkout")
      post(path, "a", 0, start).map(check(_, "QUEUED a.2 Stock.Work.Hold")) *> body(path)

  test("restart replays exactly once and keeps outstanding work after closure"):
    opened: file =>
      for
        duplicate <- post(file, "a", 0, start.replace("=", " = "))
        _          = check(duplicate, "DUPLICATE a")
        _          = assert(!duplicate.text.contains("QUEUED"))
        ack       <- run(file, "ack", "a.1")
        _          = check(ack, "ACKNOWLEDGED")
        repeat    <- run(file, "ack", "a.1")
        _          = check(repeat, "ALREADY ACKNOWLEDGED")
        _         <- post(file, "b", 1, stock)
        done      <- post(file, "c", 2, paid)
        _          = check(done, "FINISHED | revision 3 | 2 requests")
        pending   <- run(file, "pending")
      yield
        check(pending, "REQUEST a.2 at 0 Stock.Work.Hold")
        check(pending, "REQUEST c.1 at 0 Sale.Courier.Dispatch")
        assert(!pending.text.contains("Payment.Work.Charge"))

  List(
    ("a", 1, stock, "ConflictingId"),
    ("b", 0, paid, "StaleRevision"),
    ("#bad", 1, paid, "alphanumeric"),
    ("b", 1, start, "REJECT"),
    ("b", 1, "Stock.Depot.Held(order=@Else)", "outside"),
    ("b", 1, "Sale.Proof.Held(order=@Blue)", "outside"),
    ("b", 1, "broken", "V001")
  ).foreach: (id, at, event, reason) =>
    test(s"$reason when posting $event"):
      opened: file =>
        for
          before   <- Samples.read(file.toString)
          rejected <- post(file, id, at, event)
          after    <- Samples.read(file.toString)
        yield
          assertEquals(rejected.status, 1, rejected)
          check(rejected, reason)
          assertEquals(before, after)

  test("concurrent writers cannot both commit at the same revision"):
    opened: file =>
      for
        attempts <- (post(file, "x", 1, paid), post(file, "y", 1, stock)).parTupled
        current  <- run(file, "pending")
      yield
        assertEquals(List(attempts._1, attempts._2).count(_.status == 0), 1)
        check(current, "revision 2")

  test("persist deferred delivery and timers across separate invocations"):
    opened: file =>
      for
        deferred <- run(file, "defer", "a.1", "--due", Long.MaxValue.toString)
        _         = check(deferred, "DEFERRED")
        ready    <- run(file, "pending", "--ready")
        _         = assert(!ready.text.contains("REQUEST a.1"))
        _        <- run(file, "schedule", "--due", Long.MaxValue.toString, "--id", "later", stock)
        early    <- run(file, "tick")
        _         = check(early, "NO DUE TIMERS")
        _        <- run(file, "schedule", "--due", "0", "--id", "now", paid)
        fired    <- run(file, "tick")
        _         = check(fired, "ACCEPTED now")
        live     <- run(file, "pending")
      yield
        check(live, "revision 2 | 2 requests | 1 timers")
        check(live, "TIMER later")
        check(live, "REQUEST a.1 at 9223372036854775807")

  test("a rejected timer is recorded once without changing the revision"):
    opened: file =>
      for
        _        <- run(file, "schedule", "--due", "0", "--id", "duplicate", start)
        rejected <- run(file, "tick")
        _         = check(rejected, "TIMER REJECTED")
        current  <- run(file, "pending")
      yield check(current, "revision 1 | 2 requests | 0 timers")

  List("unrelated file", "vow-case 1 stale", "truncate", "corrupt").foreach: mode =>
    test(s"refuse $mode"):
      opened: file =>
        for
          before <- Samples.read(file.toString)
          damaged = mode match
                      case "corrupt"  => before.replace("post a ", "post b ")
                      case "truncate" => before.takeWhile(_ != '\n') + "\n"
                      case other      => other
          _     <- IO.blocking(Files.writeString(file, damaged))
          error <- post(file, "b", 1, paid)
          after <- Samples.read(file.toString)
        yield
          assertEquals(error.status, 1, error)
          assertEquals(after, damaged)
