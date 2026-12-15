package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite

import java.nio.file.Files

class HostTest extends CatsEffectSuite:
  private val batch = "examples/studio/batch.vow"

  List(
    (batch, "capacity Press 1 when Cover.Printing | Insert.Printing", "Cover.Machine.Print"),
    ("examples/checkout/shop.vow", "Payment.Work.Charge", "Payment commitment Payment"),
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
        val prior = folder.resolve("old.vow").toString
        val next  = folder.resolve("new.vow").toString
        val log   = folder.resolve("saved").toString
        val dest  = folder.resolve("copy")
        for
          _ <- IO.blocking:
                 val _ = Files.writeString(folder.resolve("Task.vow"), task)
                 val _ = Files.writeString(folder.resolve("old.vow"), spec(old))
                 Files.writeString(folder.resolve("new.vow"), spec(fresh))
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

  test("flow build refuses process-only experimental flag"):
    Main.execute(List("build", batch, "--experimental")).map(_.status).assertEquals(2)

  test("flow proof uses all inputs and every finite pool"):
    Samples.scratch.use: dir =>
      Main.execute(List("build", batch, "--proof", "--out", dir.toString)).flatMap: result =>
        assertEquals(result.status, 0, result)
        Samples.read(dir.resolve("Vow_Population.thy").toString).map: proof =>
          assert(proof.contains("theory Vow_Population"), proof.take(200))

  test("require explicit reconciliation when a converter changes capacity"):
    Samples.scratch.use: folder =>
      val previous = folder.resolve("old.vow")
      val current  = folder.resolve("new.vow")
      val args     = List("emit-migration", previous.toString, current.toString, "-o", folder.toString)
      for
        _ <- IO.blocking:
               val _ = Files.writeString(folder.resolve("Task.vow"), task)
               val _ = Files.writeString(previous, spec(limit.replace("1", "3")))
               Files.writeString(current, spec(limit))
        refused   <- Main.execute(args)
        revised   <- Main.execute(args :+ "--reconcile")
        generated <- Samples.read(folder.resolve("WorkFlowMigration.scala").toString)
        _         <- IO.blocking(Files.writeString(current, spec(limit).replace("offer Task.Desk.End", "")))
        broken    <- Main.execute(args :+ "--reconcile")
        _ <-
          Samples.read(folder.resolve("WorkFlowMigration.scala").toString).assertEquals(generated)
      yield
        assertEquals(refused.status, 1, refused)
        assert(refused.text.contains("V409"))
        assertEquals(revised.status, 0, revised)
        assert(revised.text.contains("RECONCILE") && !revised.text.contains("PRESERVED"))
        assert(generated.contains("requiresReconciliation: Boolean = true"))
        assertEquals(broken.status, 1, broken)
        assert(broken.text.contains("V406"))
