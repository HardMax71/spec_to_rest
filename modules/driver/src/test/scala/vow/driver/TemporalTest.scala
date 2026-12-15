package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite

import java.nio.file.Files

class TemporalTest extends CatsEffectSuite:
  private val batch    = "examples/studio/batch.vow"
  private val checkout = "examples/checkout/shop.vow"
  private val task = """edition 1 module Task version 1
    |key Job
    |source Desk = Start | A | B | Retry | Release
    |process Job by Job {
    |  state Ready | First | Second | Both | Done
    |  start Desk.Start -> Ready
    |  in Ready {
    |    on Desk.A -> First
    |    on Desk.B -> Second
    |    on Desk.Retry -> Ready
    |  }
    |  in First { on Desk.B -> Both }
    |  in Second { on Desk.A -> Both }
    |  in Both { on Desk.Release -> Done }
    |  otherwise reject No
    |}""".stripMargin

  private def fixture(
      extra: String,
      ordered: Boolean = false,
      size: Int = 1
  )(run: String => IO[Unit]): IO[Unit] =
    Samples.scratch.use: dir =>
      val path = dir.resolve("job.vow")
      val source = s"""edition 1 flow Job {
        |  use Task finish Done
        |  capacity A $size when Task.First | Task.Both
        |  capacity B 1 when Task.Second | Task.Both
        |  $extra
        |  offer Task.Desk.Start
        |  offer Task.Desk.A
        |  offer Task.Desk.B
        |  offer Task.Desk.Release
        |}""".stripMargin
      IO.blocking:
        val model = if ordered then task.replace("on Desk.B -> Second", "") else task
        val _     = Files.writeString(dir.resolve("Task.vow"), model)
        val _     = Files.writeString(path, source)
      *> run(path.toString)

  private def verify(
      path: String,
      query: String,
      status: Int,
      expected: String,
      cases: Int = 1
  ): IO[Unit] =
    Main.execute(List("verify", path, query, "--cases", cases.toString)).map: result =>
      assertEquals(result.status, status, result)
      assert(result.text.contains(expected), result)

  List(
    ("AX(Sale.Waiting)", 0, "The property holds."),
    ("EX(Sale.Sent)", 1, "V413"),
    ("AX(AX(Sale.Paid))", 1, "1. Sale.Desk.Submit"),
    ("EX(EX(Sale.Paid))", 0, "1. Sale.Desk.Submit"),
    ("EF(Sale.Reserved)", 0, "Stock.Depot.Held"),
    ("AG(Sale.Sent implies (Stock.Done and Payment.Done))", 0, "The property holds."),
    ("AG(not Sale.Paid)", 1, "Payment.Bank.Paid"),
    ("EF(Sale.Sent and Payment.Waiting)", 1, "V413"),
    ("EG(not Payment.Done)", 1, "V413"),
    ("AG(finished implies AX(finished))", 0, "The property holds."),
    ("AG(EF(finished))", 0, "The property holds."),
    ("not finished or finished and deadlock", 0, "The property holds."),
    ("EU(not Payment.Done, Sale.Reserved)", 0, "Stock.Depot.Held"),
    ("AU(not Payment.Done, Sale.Reserved)", 1, "The required condition stopped holding"),
    ("AU(not finished, finished)", 0, "The property holds."),
    ("AF(finished[1])", 0, "The property holds."),
    ("AF(Sale.Wrong)", 1, "Unknown state"),
    ("AF(Boss.Sent)", 1, "Unknown participant"),
    ("AF(Sale.Sent[0])", 1, "Case index"),
    ("AF(deadlock[1])", 1, "whole pool"),
    ("Bad(finished)", 1, "V412"),
    ("EX(finished, deadlock)", 1, "V412"),
    ("AF(", 1, "property:1:"),
    ("finished trailing", 1, "V001"),
    ("not " * 120 + "finished", 1, "V412")
  ).foreach: (query, status, expected) =>
    test(query.take(64)):
      verify(checkout, query, status, expected)

  List(
    ("EF(finished)", 0, "How to reproduce"),
    ("AG(EF(finished))", 0, "The property holds."),
    ("AF(finished)", 1, "Repeat these events\n  1. Task.Desk.Retry"),
    ("EG(not finished)", 0, "Repeat these events\n  1. Task.Desk.Retry"),
    ("AG(Task.Ready implies AF(finished))", 1, "Repeat these events\n  1. Task.Desk.Retry"),
    ("AG(not deadlock)", 0, "The property holds.")
  ).foreach: (query, status, expected) =>
    test("optional retry " + query):
      fixture("offer Task.Desk.Retry")(verify(_, query, status, expected))

  test("one case terminates but two contend in opposite orders"):
    fixture(""): file =>
      for
        _      <- verify(file, "AF(finished)", 0, "The property holds.")
        _      <- verify(file, "AF(finished)", 1, "The flow stopped before reaching", 2)
        _      <- verify(file, "EF(deadlock)", 0, "Task.Desk.A", 2)
        _      <- verify(file, "AG(deadlock implies AX(deadlock))", 0, "The property holds.", 2)
        _      <- verify(file, "AG(not (Task.Both[1] and Task.Both[2]))", 0, "The property holds.", 2)
        report <- Main.execute(List("explore", file, "--cases", "2"))
      yield
        assertEquals(report.status, 1)
        assert(report.text.contains("ERROR V406  Job is stuck."), report)
        assert(report.text.contains("[2] Task.Desk."), report)

  List(
    (false, 1, Nil, 1, "ERROR V406  Job is stuck."),
    (false, 2, Nil, 1, "3 cases"),
    (true, 1, Nil, 0, "Checked every pool size through 2 cases."),
    (true, 1, List("--proof"), 0, "cutoff_completion"),
    (true, 2, List("--proof"), 0, "cutoff_ok"),
    (true, 1, List("--budget", "30"), 3, "V403")
  ).foreach: (ordered, size, flags, status, expected) =>
    test(s"population cutoff ordered=$ordered size=$size $flags"):
      fixture("", ordered, size): file =>
        Main.execute(List("explore", file, "--any-cases") ++ flags).map: actual =>
          assertEquals(actual.status, status, actual)
          assert(actual.text.contains(expected), actual)

  test("reject sampled inputs and incomplete analyses"):
    fixture("accept Task.Desk.Retry"): file =>
      for
        _ <- verify(file, "EF(finished)", 3, "V408")
        _ <- verify(file, "Task.Done", 1, "Choose a case", 2)
        _ <- Main.execute(List("verify", batch, "AF(finished)", "--budget", "1")).map(_.status)
               .assertEquals(3)
        _ <- Main.execute(List("explore", batch, "--cases", "0")).map(_.status).assertEquals(2)
      yield ()

  test("only a true property emits a temporal certificate"):
    for
      confirmed <- Main.execute(List("verify", checkout, "AF(finished)", "--proof"))
      denied    <- Main.execute(List("verify", checkout, "AG(finished)", "--proof"))
    yield
      assert(confirmed.text.startsWith("theory Vow_Temporal"), confirmed)
      assert(confirmed.text.contains("StrongUntil True"))
      assert(confirmed.text.contains("''Sale.Sent[1]''"))
      assert(confirmed.text.contains("Some [0, 1, 2, 3, 4]"))
      assertEquals(denied.status, 1)
      assert(!denied.text.contains("theory Vow_Temporal"))

  test("the single press has independent users and a certified completion bound"):
    for
      _ <- verify(batch, "AF(finished)", 0, "33 reachable states", 2)
      _ <- verify(batch, "EF(finished[1] and not finished[2])", 0, "How to reproduce", 2)
      _ <- verify(batch, "EX(Insert.Queued[2])", 0, "1. [2]", 2)
      _ <- verify(
             batch,
             "AG(not (Cover.Printing[1] and Insert.Printing[2]))",
             0,
             "The property holds.",
             2
           )
      report <- Main.execute(List("explore", batch, "--cases", "2", "--proof"))
    yield
      assert(report.text.contains("case_count = 2"))
      assert(report.text.contains(raw"n \<le> 8"))
