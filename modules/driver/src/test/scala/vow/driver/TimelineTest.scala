package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite

import java.nio.file.Files
import java.nio.file.Path

class TimelineTest extends CatsEffectSuite:
  private val flow =
    """edition 1 flow Check {
      |  use Task finish Done
      |  accept Task.Desk.Start
      |  accept Task.Desk.End
      |}""".stripMargin

  private def fixture(
      folder: Path,
      condition: String,
      extra: String = "",
      offers: String = flow,
      pair: Boolean = false
  ): IO[String] =
    val other  = if pair then ", later" else ""
    val fields = if pair then ", later: Time" else ""
    val model = s"""edition 1 module Task version 1
      |key Job
      |instant Time
      |source Desk = Start(at: Time) | End(now: Time$fields)
      |process Job by Job {
      |  state Waiting(at: Time) | Done
      |  start Desk.Start(at) -> Waiting(at)
      |  in Waiting(at) {
      |    on Desk.End(now$other) when $condition -> Done $extra
      |  }
      |  otherwise reject No
      |}""".stripMargin
    IO.blocking:
      val _ = Files.createDirectories(folder)
      val _ = Files.writeString(folder.resolve("Task.vow"), model)
      Files.writeString(folder.resolve("demo.vow"), offers).toString

  private val ordinary = List(
    ("now >= at", List("explore"), 0, "within 2 accepted external events"),
    ("now >= at", List("explore", "--any-cases", "--proof"), 0, "pool_completion"),
    ("now > at", List("explore"), 1, "at=9223372036854775807ms"),
    ("now < at", List("explore"), 1, "at=0ms"),
    ("now > at", List("verify", "AG(not deadlock)"), 1, "at=9223372036854775807ms"),
    ("now >= at", List("verify", "AF(finished)", "--cases", "2"), 0, "The property holds."),
    ("now > at", List("verify", "EF(deadlock)", "--proof"), 0, "theory Vow_Temporal"),
    ("now > at", List("explore", "--budget", "30", "--proof"), 3, "V403")
  ).map(row => (row, "", List.empty[String]))

  private val countdown = List(
    ("now >= at", List("explore"), 0, "9223372036854775809"),
    ("now <= at", List("explore", "--cases", "2"), 0, "18446744073709551618"),
    ("now >= at", List("explore", "--any-cases", "--proof"), 0, "countdown_completion"),
    ("now <= at", List("verify", "AF(finished)", "--proof"), 0, "theory Vow_Temporal"),
    ("now >= at", List("verify", "AG(not deadlock)"), 0, "The property holds."),
    ("now >= at", List("verify", "EF(Task.Done)"), 0, "The property holds."),
    ("now > at", List("explore", "--proof"), 1, "V407")
  ).map(row => (row, "else -> Waiting(at = now)", List("--budget", "1000")))

  (ordinary ++ countdown).foreach: (row, extra, args) =>
    val (guard, command, status, expected) = row
    test(s"$guard $command $extra"):
      Samples.scratch.use: folder =>
        for
          file   <- fixture(folder, guard, extra)
          result <- Main.execute(command.head :: file :: command.tail ::: "--all-inputs" :: args)
        yield
          assertEquals(result.status, status, result)
          assert(result.text.contains(expected), result)
          if status != 0 then assert(!result.text.contains("theory "))

  List(
    ("-> Waiting(at)", 0, 0),
    ("when now <= at -> Review(at) else -> Waiting(at)", 1, 0),
    ("-> Review(at)", 1, 1)
  ).foreach: (rule, inevitable, possible) =>
    test(s"recovery and termination when the second event has rule $rule"):
      Samples.scratch.use: folder =>
        val source = folder.resolve("Task.vow")
        for
          file <- fixture(folder, "now >= at", "else -> Review(at = now)")
          _ <- IO.blocking:
                 val alternating = Files.readString(source)
                   .replace("| Done", "| Review(at: Time) | Done")
                   .replace(
                     "otherwise reject No",
                     s"in Review(at) { on Desk.End(now) $rule } otherwise reject No"
                   )
                 Files.writeString(source, alternating)
          result   <- Main.execute(List("explore", file, "--all-inputs", "--proof"))
          eventual <- Main.execute(List("verify", file, "AF(finished)", "--all-inputs"))
          recovery <- Main.execute(List("verify", file, "AG(EF(finished))", "--all-inputs"))
        yield
          assertEquals(result.status, inevitable, result)
          assert(
            result.text.contains(if inevitable == 0 then "countdown_completion" else "V407"),
            result
          )
          assertEquals(eventual.status, inevitable, eventual)
          assertEquals(recovery.status, possible, recovery)

  List(("Done", 0), ("Earlier(at)", 1)).foreach: (exit, status) =>
    test(s"opposite timestamp directions with a return to $exit"):
      Samples.scratch.use: folder =>
        val source = s"""edition 1 module Task version 1
          |key Job
          |instant Time
          |source Desk = Start(at: Time) | End(now: Time)
          |process Job by Job {
          |  state Earlier(at: Time) | Later(at: Time) | Done
          |  start Desk.Start(at) -> Earlier(at)
          |  in Earlier(at) {
          |    on Desk.End(now) when now < at -> Earlier(at = now) else -> Later(at)
          |  }
          |  in Later(at) {
          |    on Desk.End(now) when now > at -> Later(at = now) else -> $exit
          |  }
          |  otherwise reject No
          |}""".stripMargin
        for
          file <- IO.blocking:
                    val _ = Files.writeString(folder.resolve("Task.vow"), source)
                    Files.writeString(folder.resolve("demo.vow"), flow).toString
          args    = List(file, "--all-inputs", "--budget", "1000")
          result <- Main.execute("explore" :: args)
          proof  <- Main.execute("explore" :: "--proof" :: args)
        yield
          assertEquals(result.status, status, result)
          assertEquals(proof.status, status, proof)
          if status == 0 then
            assert(result.text.contains("18446744073709551617"), result)
            assert(proof.text.contains("remaining to earliest"), proof)
          else assert(proof.text.contains("V407"), proof)

  test("a changing clock must refine across multiple events before certifying progress"):
    Samples.scratch.use: folder =>
      for
        file   <- fixture(folder, "now > at", "else -> Waiting(at = now)")
        result <- Main.execute(List("verify", file, "AG(EF(finished))", "--all-inputs"))
      yield assertEquals(result.status, 0, result)

  test("two later instants cannot fit in the last millisecond"):
    Samples.scratch.use: folder =>
      for
        file   <- fixture(folder, "now > at and later > now", pair = true)
        result <- Main.execute(List("explore", file, "--all-inputs"))
      yield
        assertEquals(result.status, 1, result)
        assert(result.text.contains("at=9223372036854775806ms"), result)

  test("a receipt at 500ms exposes a counterexample at the next millisecond"):
    Samples.scratch.use: folder =>
      val offers = flow.replace("accept Task.Desk.End", "offer Task.Desk.End(now=500ms)")
      for
        file   <- fixture(folder, "now >= at", offers = offers)
        result <- Main.execute(List("explore", file, "--all-inputs"))
      yield
        assertEquals(result.status, 1, result)
        assert(result.text.contains("at=501ms"), result)

  test("compare versions over one timeline including timestamps pinned by either flow"):
    Samples.scratch.use: folder =>
      val offer = flow.replace("}", "offer Task.Desk.End(now=9223372036854775806ms) }")
      for
        old     <- fixture(folder.resolve("old"), "now >= at", offers = offer)
        same    <- fixture(folder.resolve("same"), "at <= now")
        changed <- fixture(folder.resolve("changed"), "now > at")
        kept    <- Main.execute(List("diff", old, same, "--all-inputs"))
        diff    <- Main.execute(List("diff", old, changed, "--all-inputs"))
      yield
        assertEquals(kept.status, 0, kept)
        assertEquals(diff.status, 1, diff)
        assert(diff.text.contains("V409"), diff)
