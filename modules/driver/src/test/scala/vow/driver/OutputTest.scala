package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Position
import vow.Problem

import java.nio.file.Files

class OutputTest extends CatsEffectSuite:
  private val process  = "examples/refunds.vow"
  private val checkout = "examples/checkout/shop.vow"
  private val payments = "examples/checkout/payments.vow"

  private def check(response: Response, status: Int, title: String, evidence: List[String]): Unit =
    assertEquals(response.status, status, response.text)
    assert(response.ascii.startsWith(title), response.text)
    assert(response.ascii.forall(c => c == '\n' || c >= ' ' && c <= '~'))
    evidence.foreach(part => assert(response.ascii.contains(part), response.text))

  List(
    (
      List("check", process),
      0,
      "PASS  Shop.Returns v1",
      List("1 expectation across 7 representative inputs.", "Z3 checked the typed inputs.")
    ),
    (
      List("explore", checkout),
      0,
      "PASS  Checkout",
      List("within 3 accepted external events", "5 reachable states and 3 inputs")
    ),
    (List("explore", payments), 0, "LIMITED  Payments", List("supplied examples", "--all-inputs")),
    (
      List("explore", payments, "--all-inputs"),
      0,
      "PASS  Payments",
      List("Covered every allowed input", "7 reachable states and 6 inputs")
    ),
    (
      List("check", "examples/refund-events.vow"),
      0,
      "LIMITED",
      List("No events were run.", "vow run PROCESS.vow examples/refund-events.vow")
    ),
    (
      List("check", "examples/loans/upgrade.vow"),
      0,
      "LIMITED",
      List("vow diff OLD.vow NEW.vow --migration examples/loans/upgrade.vow")
    ),
    (
      List("explore", checkout, "--budget", "2"),
      3,
      "INCONCLUSIVE V403  Checkout",
      List("Participants  3", "Budget        2", "without --budget 2")
    ),
    (
      List("check", process, "--budget", "1"),
      3,
      "INCONCLUSIVE V202",
      List("4 checks", "remaining budget", "Inspector.Passed", "without --budget 1")
    ),
    (
      List("verify", checkout, "AF(finished)"),
      0,
      "PASS  Checkout",
      List("AF(finished)", "The property holds.")
    ),
    (
      List("diff", Samples.first, Samples.second),
      0,
      "REVIEW  Freight.Desk v1 -> v2",
      List(
        "1. Desk.Open(places=2, cents=1)",
        "Before    Move to Waiting",
        "request Booking.Reserve",
        "After     Reject with NotApplicable",
        "15 representative inputs"
      )
    ),
    (
      List(
        "diff",
        "examples/loans/v1.vow",
        "examples/loans/v2.vow",
        "--migration",
        "examples/loans/upgrade.vow"
      ),
      0,
      "REVIEW  Library.Loans v1 -> v2",
      List("survive the migration", "Shelf.Store", "Inventory.Restock")
    ),
    (List("diff", process, process), 0, "PASS  Shop.Returns", List("same decisions")),
    (
      List("check", "missing-input.vow"),
      4,
      "ERROR V004",
      List("File not found", "missing-input.vow")
    )
  ).foreach: (args, status, title, evidence) =>
    test(args.mkString(" ")):
      Main.execute(args).map(check(_, status, title, evidence))

  List(
    (
      process,
      "amount < limit",
      "amount <",
      "V001",
      List(":15:", "Expected a field name or a value here.")
    ),
    (
      process,
      "on Manager.Approve",
      "on Manager.Approved",
      "V106",
      List(":21:", "Did you mean 'Manager.Approve'?")
    ),
    (
      process,
      "amount: Cents",
      "amount: Cent",
      "V104",
      List(":6:28", "^^^^", "Did you mean 'Cents'?")
    ),
    (
      process,
      "amount < limit",
      "amount <= limit",
      "V204",
      List(
        ":18:12",
        "Pending(amount=1, limit=1)",
        "Event     Inspector.Passed",
        "Expected  Move to Review(amount=1)",
        "Actual    Move to Requested and request Refunds.Pay(amount=1)",
        "rule on line 15."
      )
    ),
    (
      "examples/credits/v2.vow",
      "Escalated(account, amount) emit Support.Investigate(account, amount)",
      "Paid",
      "V210",
      List("Keep Reimburse", "Bank.Paid", "Actual    Move to Paid", "line 30.")
    )
  ).foreach: (file, before, after, code, evidence) =>
    test(s"$code identifies the conflicting input and what to check"):
      Samples.scratch.use: folder =>
        val path = folder.resolve("test.vow")
        for
          source <- Samples.read(file)
          _      <- IO.blocking(Files.writeString(path, source.replace(before, after)))
          failed <- Main.execute(List("check", path.toString))
        yield check(failed, 1, s"ERROR $code", evidence)

  List(
    (
      checkout,
      "offer Stock.Depot.Held(order = @Blue)",
      "",
      "V406",
      List(
        "1. Sale.Desk.Submit(order=@Blue)",
        "2. Payment.Bank.Paid(order=@Blue)",
        "Stock    Waiting(order=@Blue)",
        "Check whether Stock.Depot.Held should be allowed."
      )
    ),
    (
      "examples/checkout/instalments.vow",
      "capacity Terminal 2",
      "capacity Terminal 3",
      "V413",
      List(
        ":12:",
        "check 2 cases",
        "These states must never occur together\n  case 1  Deposit.Waiting\n  case 1  Balance.Waiting\n  case 2  Deposit.Waiting",
        "1. [1] Deposit.Billing.Collect",
        "2. [1] Balance.Billing.Collect",
        "3. [2] Deposit.Billing.Collect",
        "[2] Deposit  Waiting"
      )
    )
  ).foreach: (file, before, after, code, evidence) =>
    test(s"$code gives the steps in order and the participant states"):
      Samples.read(file).flatMap: source =>
        FlowFile.open(file, vow.Verify.DefaultBudget, Some(source.replace(before, after))).map:
          result =>
            val response = result.fold(identity, _.completion(vow.Verify.DefaultBudget))
            check(response, 1, s"ERROR $code", evidence)

  test("a source marker stays aligned after escaping a tab and non-ASCII text"):
    IO:
      val input   = Driver.Input("a.vow", "\t\u00e9 Bad")
      val problem = Problem("V104", Position(1, 4), "Unknown type 'Bad'.")
      val report  = input.failure(List(problem))
      val source  = report.ascii.linesIterator.find(_.contains("| ")).getOrElse(fail(report.ascii))
      val marker  = report.ascii.linesIterator.find(_.contains("^^^")).getOrElse(fail(report.ascii))
      assert(source.contains("\\u00e9"))
      assertEquals(source.indexOf("Bad"), marker.indexOf("^^^"))
