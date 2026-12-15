package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite

import java.nio.file.Files

class HostTest extends CatsEffectSuite:
  private val batch = "examples/studio/batch.flow"

  List(
    (batch, "capacity Press 1 when Cover.Printing | Insert.Printing", "Cover.Machine.Print"),
    ("examples/checkout/shop.flow", "Payment.Work.Charge", "Payment commitment Payment"),
    ("examples/printing/v2.vow", "journal Produce", "Authenticate the author"),
    ("examples/deliveries/v2.vow", "commitment Deliver", "trusted readings")
  ).foreach: (path, first, second) =>
    test(s"inspect execution requirements for $path"):
      Main.execute(List("inspect", path, "--requirements")).map: result =>
        assertEquals(result.status, 0, result)
        List(first, second, "HOST REQUIREMENTS", "Host behavior has not been tested").foreach(
          text =>
            assert(result.text.contains(text), result)
        )
        assertEquals(result.text, result.ascii)
        assert(!result.text.contains("Sale.Billing.Collect"))
        assert(!result.text.contains("Slot.Front.Queue"))

  private lazy val limit = "capacity Press 1 when Task.Active"
  private lazy val task = """edition 1 module Editor version 1
    |key Job
    |source Desk = Start | End
    |process Task by Job {
    |  state Active | Paused | Done
    |  start Desk.Start -> Active
    |  in Active { on Desk.End -> Done }
    |  otherwise reject No
    |}""".stripMargin
  private def spec(constraint: String): String =
    s"""edition 1 flow Work {
       |  use Task finish Done
       |  $constraint
       |  offer Task.Desk.Start
       |  offer Task.Desk.End
       |}""".stripMargin

  List(
    ("", limit, "Added: capacity"),
    (limit, "", "Removed: capacity"),
    (limit, limit.replace("1", "2"), "Press 2"),
    (limit, limit + " | Task.Paused", "Task.Paused")
  ).foreach: (old, fresh, message) =>
    test(s"check all shared holders on upgrade from [$old] to [$fresh]"):
      Samples.scratch.use: folder =>
        val prior = folder.resolve("old.flow").toString
        val next  = folder.resolve("new.flow").toString
        val log   = folder.resolve("saved").toString
        val dest  = folder.resolve("copy")
        for
          _ <- IO.blocking:
                 val _ = Files.writeString(folder.resolve("Task.vow"), task)
                 val _ = Files.writeString(folder.resolve("old.flow"), spec(old))
                 Files.writeString(folder.resolve("new.flow"), spec(fresh))
          posted <- Main.execute(List(
                      "post",
                      prior,
                      log,
                      "--case",
                      "A",
                      "--id",
                      "open",
                      "--at",
                      "0",
                      "Task.Desk.Start"
                    ))
          report  <- Main.execute(List("diff", prior, next))
          upgrade <- Main.execute(List("upgrade", prior, next, log, "--out", dest.toString))
          exists  <- IO.blocking(Files.exists(dest))
        yield
          assertEquals(posted.status, 0, posted)
          assertEquals(report.status, 1, report)
          assert(report.text.contains("V409") && report.text.contains(message), report)
          assertEquals(upgrade.status, 1, upgrade)
          assert(upgrade.text.contains("V414") && upgrade.text.contains(message), upgrade)
          assert(!exists)

  test("emit-tests reconstructs the flow checks independently of a host"):
    Samples.scratch.use: folder =>
      val out  = List(batch, "--out", folder.toString)
      val file = folder.resolve("PrintBatchFlowChecks.scala").toString
      for
        tests  <- Main.execute("emit-tests" :: out)
        before <- Samples.read(file)
        build  <- Main.execute("build" :: out)
        after  <- Samples.read(file)
        code   <- Samples.read(folder.resolve("PrintBatchFlow.scala").toString)
      yield
        assertEquals(tests.status, 0, tests)
        assertEquals(build.status, 0, build)
        assertEquals(before, after)
        assertEquals(tests.text.linesIterator.size, 1)
        assertEquals(build.text.linesIterator.size, 2)
        assert(!code.contains("java.") && !code.contains("vow.driver"))
        assert(before.contains("def checkHost"))

  List("--experimental", "--proof").foreach: flag =>
    test(s"flow build refuses process-only $flag"):
      Main.execute(List("build", batch, flag)).map(_.status).assertEquals(2)
