package vow.driver

import cats.effect.IO
import cats.syntax.all.*
import munit.CatsEffectSuite

import java.nio.file.Files
import java.nio.file.Path

class StoreTest extends CatsEffectSuite:
  private val source = "examples/checkout/shop.vow"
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

  test("normal reads and upgrades reject a directory before reading the case log"):
    Samples.scratch.use: dir =>
      val dest = dir.resolve("next")
      for
        path <- IO.blocking(Files.createDirectory(dir.resolve("existing")))
        read <- run(path, "pending")
        upgrade <-
          Main.execute(List("upgrade", source, source, path.toString, "--out", dest.toString))
        created <- IO.blocking(Files.exists(dest))
      yield
        List(read, upgrade).foreach: response =>
          assertEquals(response.status, 1, response)
          check(response, "V410")
          check(response, "regular")
        assert(!created)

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
          if mode == "truncate" then check(error, "checksum or replay mismatch")
          assertEquals(after, damaged)

  test("split and merge internal work without redelivering accepted requests"):
    opened: file =>
      val added  = "examples/checkout/record.vow"
      val newer  = file.resolveSibling("newer")
      val merged = file.resolveSibling("merged")
      def convert(from: String, to: String, old: Path, dest: Path): IO[Response] =
        Main.execute(List("upgrade", from, to, old.toString, "--out", dest.toString))
      for
        _       <- run(file, "ack", "a.1")
        _       <- run(file, "schedule", "--due", "0", "--id", "s", stock)
        _       <- post(file, "p", 1, paid)
        before  <- Samples.read(file.toString)
        split   <- convert(source, added, file, newer)
        _        = check(split, "Audit.Recorded(order=@Blue)")
        _        = check(split, "revision 2 | 1 requests | 1 timers")
        refused <- convert(source, added, file, newer)
        _        = check(refused, "new output file")
        _       <- convert(added, source, newer, merged)
        replay  <- Samples.read(merged.toString)
        left    <- Samples.read(file.toString)
        after   <- Main.execute(List("tick", added, newer.toString))
      yield
        assertEquals(left, before)
        assertEquals(replay, before)
        check(after, "FINISHED | revision 3")

  test("reject a history where the new flow closes at a different point"):
    opened: file =>
      val incompatible = file.resolveSibling("earlier.vow")
      val out          = file.resolveSibling("newcase")
      for
        _        <- post(file, "p", 1, paid)
        _        <- post(file, "s", 2, stock)
        directory = Path.of(source).getParent
        _ <- List("Sale.vow", "Stock.vow", "Payment.vow").traverse_ { name =>
               List(name, name + ".lock").traverse_(part =>
                 IO.blocking(Files.copy(directory.resolve(part), file.resolveSibling(part)))
               )
             }
        _ <- IO.blocking(Files.createDirectory(file.resolveSibling("Shop")))
        _ <- IO.blocking(Files.copy(
               directory.resolve("Shop/Types.v1.vow"),
               file.resolveSibling("Shop/Types.v1.vow")
             ))
        spec <- Samples.read(source)
        _ <-
          IO.blocking(Files.writeString(incompatible, spec.replace("finish Sent", "finish Paid")))
        failed <- Main.execute(List(
                    "upgrade",
                    source,
                    incompatible.toString,
                    file.toString,
                    "--out",
                    out.toString
                  ))
      yield
        assertEquals(failed.status, 1, failed)
        check(failed, "Entry 3")
        assert(!Files.exists(out))
