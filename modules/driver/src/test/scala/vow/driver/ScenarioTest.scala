package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Compare
import vow.Verify

import java.nio.file.Files

class ScenarioTest extends CatsEffectSuite:
  private val base = """edition 1
    |module Test.Claims version 1
    |key Job
    |key Ref
    |type Count = Int[1..500]
    |source Inbox = Open(id: Ref, count: Count) | Done(id: Ref)
    |sink Stock = Take(count: Count) | Log(id: Ref)
    |process Claim by Job {
    |  state Waiting(id: Ref, count: Count) | Closed
    |  start Inbox.Open(id, count) -> Waiting(id, count)
    |  in Waiting(id, count) {
    |    on Inbox.Done(id as seen) when seen == id
    |      -> Closed emit Stock.Take(count) emit Stock.Log(id)
    |  }
    |  otherwise reject Stale
    |}
    |""".stripMargin
  private val actions = """Inbox.Open(count = 37, id = @A) -> Waiting(id = @A, count = 37)
    |Inbox.Done(id = @B) -> reject Stale
    |Inbox.Done(id = @A) -> Closed emit Stock.Take(count = 37) emit Stock.Log(id = @A)
    |Inbox.Done(id = @A) -> reject Stale""".stripMargin
  private val claim = s"expect Retry {\n$actions\n}"

  private def check(source: String): Verify.Checked =
    Samples.check(source).fold(errors => fail(errors.mkString(", ")), identity)

  List(
    ("missing answer", " -> Waiting(id = @A, count = 37)", "", "V115"),
    ("duplicate identity", "count = 37, id = @A", "count = 37, id = @A, id = @B", "V101"),
    ("no bare names", "id = @A", "id", "V114"),
    ("no key as number", "count = 37", "count = @A", "V114"),
    ("no number as key", "id = @A", "id = 4", "V112"),
    ("bounds", "count = 37", "count = 501", "V111"),
    ("input shape", "Inbox.Open", "Inbox.Unknown", "V106"),
    ("request direction", "Stock.Log", "Inbox.Done", "V106"),
    ("stored state shape", "Inbox.Open", "in Waiting(id = @A) Inbox.Open", "V107"),
    ("first rejection", "id = @B", "id = @A", "V208"),
    ("wrong key", "Stock.Log(id = @A)", "Stock.Log(id = @B)", "V208"),
    (
      "request order",
      "Stock.Take(count = 37) emit Stock.Log(id = @A)",
      "Stock.Log(id = @A) emit Stock.Take(count = 37)",
      "V208"
    )
  ).foreach: (name, from, to, code) =>
    test(name):
      IO:
        val errors = Samples.check(base + claim.replace(from, to)).fold(identity, _ => fail(name))
        assert(errors.exists(p => p.code == code && p.at.line >= 17), errors)

  test("named examples distinguish keys, preserve a rejected state and prevent a second delivery"):
    Samples.scratch.use: folder =>
      for
        path       <- IO.blocking(Files.writeString(folder.resolve("model.vow"), base + claim))
        inspection <- Main.execute(List("inspect", path.toString))
        report     <- Main.execute(List("run", path.toString))
        built      <- Main.execute(List("build", path.toString, "-o", folder.toString))
        tests      <- Samples.read(folder.resolve("ClaimDecisionChecks.scala").toString)
      yield
        assertEquals(report.status, 0, report.ascii)
        assertEquals(built.status, 0, built.ascii)
        assert(inspection.ascii.contains("expect Retry | 4 steps"), inspection.ascii)
        List(
          "SIMULATED",
          "no requests sent",
          "Retry",
          "2. Waiting(id=@A, count=37) / Inbox.Done(id=@B) -> reject Stale",
          "3. Waiting(id=@A, count=37)\n     on Inbox.Done(id=@A)\n     -> Closed" +
            "\n     emit Stock.Take(count=37)\n     emit Stock.Log(id=@A)",
          "4. Closed / Inbox.Done",
          "otherwise line"
        ).foreach: part =>
          assert(report.ascii.contains(part), report.ascii)
        assertEquals(tests.linesIterator.count(_.contains("Retry step")), 4)
        assert(tests.contains("\"@B\""))

  test("compare replays a removed example after a version bump and detects a narrower guard"):
    IO:
      val before    = check(base + claim)
      val candidate = base.replace("version 1", "version 2")
      val bumped    = check(candidate)
      val narrowed  = check(candidate.replace("seen == id", "seen == id and count > 40"))
      val review =
        Compare(before, bumped, Verify.DefaultBudget).fold(p => fail(p.message), identity)
      assert(!review.broken)
      assert(review.render.contains("Retry"))
      val report =
        Compare(before, narrowed, Verify.DefaultBudget).fold(p => fail(p.message), identity)
      assert(report.broken, report.render)
      assert(report.render.contains("Previous example failed\n  Retry step 3"), report.render)
      assert(report.render.contains("count=37"), report.render)

  test("editing a named case is visible while line movement and argument order are immaterial"):
    IO:
      val before = check(base + claim)
      val reordered =
        check(base + "\n" + claim.replace("count = 37, id = @A", "id = @A, count = 37"))
      val changed = check(base + claim.replace("37", "38"))
      def compare(other: Verify.Checked): Compare.Report =
        Compare(before, other, Verify.DefaultBudget).fold(p => fail(p.message), identity)
      assert(compare(reordered).changes.isEmpty)
      assert(compare(changed).render.contains("Example 'Retry' changed."))

  test("an error points at the offending trace event and blocks both build modes"):
    Samples.scratch.use: folder =>
      val bad = actions.replace("Stock.Log(id = @A)", "Stock.Log(id = @B)")
      for
        program    <- IO.blocking(Files.writeString(folder.resolve("base.vow"), base))
        trace      <- IO.blocking(Files.writeString(folder.resolve("bad.vow"), bad))
        failed     <- Main.execute(List("run", program.toString, trace.toString))
        absent     <- Main.execute(List("run", program.toString))
        _          <- IO.blocking(Files.writeString(program, base + s"expect Fail { $bad }"))
        args        = List("build", program.toString, "-o", folder.resolve("out").toString)
        build      <- Main.execute(args)
        experiment <- Main.execute(args :+ "--experimental")
        created    <- IO.blocking(Files.exists(folder.resolve("out")))
      yield
        assertEquals(failed.status, 1)
        List(
          "ERROR V208",
          "bad.vow:3:1",
          "Trace failed at step 3.",
          "Stock.Log(id=@B)",
          "Stock.Log(id=@A)",
          "on line"
        ).foreach: part =>
          assert(failed.ascii.contains(part), failed.ascii)
        assert(absent.ascii.contains("V209"))
        assertEquals(build.status, 1)
        assertEquals(experiment.status, 1)
        assert(!created)

  test("a trace may resume a saved case and omit an expected answer"):
    Main.execute(List("run", "examples/refunds.vow", "examples/refund-events.vow")).map: result =>
      assertEquals(result.status, 0)
      assert(result.ascii.contains("Review(amount=5000)\n     else line 15"), result.ascii)
      assert(
        result.ascii.contains("Requested / Manager.Approve -> reject OutOfOrder"),
        result.ascii
      )

  test("exceeding the history budget fails with no partial result"):
    Samples.scratch.use: folder =>
      for
        program <- IO.blocking(Files.writeString(folder.resolve("input.vow"), base))
        trace <-
          IO.blocking(Files.writeString(folder.resolve("many.vow"), "Inbox.Done(id = @A)\n" * 11))
        answer <- Main.execute(List("run", program.toString, trace.toString, "--budget", "10"))
      yield
        assertEquals(answer.status, 3, answer.ascii)
        assert(answer.ascii.contains("V207"))
        assert(!answer.ascii.contains("SIMULATED"))
