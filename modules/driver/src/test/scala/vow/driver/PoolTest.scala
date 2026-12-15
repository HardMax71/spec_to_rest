package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.syntax.Parser

import java.nio.file.Files
import java.nio.file.Path

class PoolTest extends CatsEffectSuite:
  private val batch  = "examples/studio/batch.vow"
  private val open   = "Slot.Desk.Open"
  private val choose = "Slot.Desk.Choose(first=Insert)"

  private def run(path: Path, key: String, cmd: String, args: String*): IO[Response] =
    Main.execute(List(cmd, batch, path.toString, "--case", key) ++ args)

  private def post(path: Path, key: String, at: Int, event: String): IO[Response] =
    run(path, key, "post", "--at", at.toString, "--id", s"i$at", event)

  private def pair(use: Path => IO[Unit]): IO[Unit] =
    Samples.scratch.use: dir =>
      val path = dir.resolve("pool")
      for
        a <- post(path, "A", 0, open)
        b <- post(path, "B", 0, open)
        _  = assertEquals(a.status, 0, a)
        _  = assertEquals(b.status, 0, b)
        _ <- use(path)
      yield ()

  test("capacity is shared until both jobs finish, even across a pool upgrade"):
    pair: path =>
      val next = path.resolveSibling("new")
      for
        held      <- post(path, "A", 1, choose)
        before    <- Samples.read(path.toString)
        busy      <- post(path, "B", 1, choose)
        after     <- Samples.read(path.toString)
        moved     <- Main.execute(List("upgrade", batch, batch, path.toString, "--out", next.toString))
        switch    <- post(next, "A", 2, "Insert.Press.Printed")
        again     <- post(next, "B", 1, choose)
        done      <- post(next, "A", 3, "Cover.Press.Printed")
        accepted  <- post(next, "B", 1, choose)
        duplicate <- post(next, "B", 1, choose)
      yield
        assert(held.text.contains("QUEUED i1.1 Insert.Machine.Print"), held)
        assertEquals(after, before)
        assert(busy.text.startsWith("V411"), busy)
        assert(!busy.text.contains("QUEUED"))
        assert(moved.text.contains("2 cases"), moved)
        assertEquals(switch.status, 0, switch)
        assert(again.text.startsWith("V411"), again)
        assert(done.text.contains("FINISHED"), done)
        assertEquals(accepted.status, 0, accepted)
        assert(duplicate.text.contains("DUPLICATE i1"), duplicate)

  test("a timer waiting for capacity can be retried without losing it"):
    pair: path =>
      for
        _       <- post(path, "A", 1, choose)
        timer   <- run(path, "B", "schedule", "--due", "0", "--id", "timer", choose)
        blocked <- run(path, "B", "tick")
        waiting <- run(path, "B", "pending", "--ready")
        _       <- post(path, "A", 2, "Insert.Press.Printed")
        _       <- post(path, "A", 3, "Cover.Press.Printed")
        fired   <- run(path, "B", "tick")
      yield
        assertEquals(timer.status, 0, timer)
        assert(blocked.text.startsWith("V411"), blocked)
        assert(waiting.text.contains("TIMER timer"), waiting)
        assert(fired.text.contains("ACCEPTED timer"), fired)

  test("two workers prepare from one exact snapshot without publishing it"):
    pair: path =>
      def propose(key: String): IO[Response] =
        run(
          path,
          key,
          "post",
          "--at",
          "1",
          "--id",
          "reserve",
          choose,
          "--propose",
          path.resolveSibling(key).toString
        )
      for
        before    <- Samples.read(path.toString)
        a         <- propose("A")
        b         <- propose("B")
        candidate <- Samples.read(path.resolveSibling("A").toString)
        other     <- Samples.read(path.resolveSibling("B").toString)
        after     <- Samples.read(path.toString)
        occupied  <- post(path.resolveSibling("A"), "B", 1, choose)
        collision <- propose("A")
      yield
        assertEquals(after, before)
        assertNotEquals(candidate, other)
        assert(
          a.text.startsWith(s"PROPOSAL ${Parser.digest(before)} ${Parser.digest(candidate)}\n"),
          a
        )
        assert(b.text.startsWith(s"PROPOSAL ${Parser.digest(before)} ${Parser.digest(other)}\n"), b)
        assert(occupied.text.startsWith("V411"), occupied)
        assertEquals(collision.status, 1, collision)
        assert(collision.text.contains("V410 Use a fresh proposal path"), collision)

  test("reject missing case, invalid identifier, changed owner and excess work"):
    pair: path =>
      for
        single   <- Main.execute(List("pending", batch, path.toString))
        bad      <- run(path, "../wrong", "pending")
        short    <- run(path, "C", "pending", "--budget", "1")
        contents <- Samples.read(path.toString)
        _        <- IO.blocking(Files.writeString(path, contents.replace("\nB\n", "\nC\n")))
        tampered <- run(path, "C", "pending")
      yield
        assert(single.text.contains("--case"), single)
        assertEquals(bad.status, 1)
        assertEquals(short.status, 3)
        assert(tampered.text.contains("checksum"), tampered)

  List(
    ("capacity Room 0 when One.Open", "positive"),
    ("capacity Room 2 when One.Missing", "Unknown state"),
    ("capacity Room 2 when One.Final", "final state"),
    ("capacity Room 1 when One.Open | One.Open", "Duplicate"),
    ("capacity Room 1 when One.Open capacity Room 2 when One.Open", "Duplicate")
  ).foreach: (rule, error) =>
    test(rule):
      Samples.scratch.use: dir =>
        val spec = dir.resolve("single.vow")
        val model =
          "edition 1 module One version 1 key J source X = Start process Task by J { state Open | Final start X.Start -> Open otherwise reject No }"
        IO.blocking:
          val _ = Files.writeString(dir.resolve("One.vow"), model)
          val _ = Files.writeString(
            spec,
            s"edition 1 flow Test { use One finish Final $rule offer One.X.Start }"
          )
        *> FlowFile.explore(spec.toString, 100).map: report =>
          assertEquals(report.status, 1)
          assert(report.text.contains(error), report)
