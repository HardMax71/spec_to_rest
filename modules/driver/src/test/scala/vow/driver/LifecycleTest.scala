package vow.driver

import munit.CatsEffectSuite
import vow.Compare
import vow.Inspect
import vow.Migration
import vow.Problem
import vow.Scenario
import vow.Verify
import vow.syntax.Parser

class LifecycleTest extends CatsEffectSuite:
  private val supply  = Samples.read("examples/orders/v1.vow")
  private val mapping = "edition 1 module Stock.Orders version 1 -> 2 process Supply"
  private val remedy  = "compensate Restore on Ledger.Credited into Restored"

  private def accept[A](result: Either[List[Problem], A]): A =
    result.fold(errors => fail(errors.mkString(", ")), identity)

  private def checked(input: String): Verify.Checked =
    accept(Samples.check(input))

  List(
    ("zero balance", "Int[1..", "Int[0..", "V131"),
    ("singleton balance", "Int[1..1000000]", "Int[1..1]", "V131"),
    ("key balance", "type Units = Int[1..1000000]", "key Units", "V131"),
    ("missing original amount", "from total", "from other", "V128"),
    ("balance overlaps the terms", "remaining units", "remaining order", "V101"),
    ("unknown reporter", "partial on Depot.Progress", "partial on Depot.Other", "V106"),
    (
      "missing amount on evidence",
      "source Ledger = Credited(order: Order, units: Units)",
      "source Ledger = Credited(order: Order)",
      "V128"
    ),
    ("same receipt twice", "on Ledger.Credited into", "on Depot.Completed into", "V101"),
    ("issuing with a progress report", "issue on Shop.Accept", "issue on Depot.Progress", "V127"),
    ("duplicate duty", "compensate Restore ", "compensate Ship ", "V101"),
    ("unknown cancellation state", "cancel in Stopping", "cancel in Delivered", "V131"),
    ("no fulfillment record", "into Delivered", "", "V131"),
    ("merge release and delivery", "into Returning", "into Delivered", "V101"),
    ("enter pending on compensation", "into Restored", "into Open", "V131"),
    (
      "missing delivery audit",
      "Delivered(order: Order, total: Units, units: Units)",
      "Delivered(order: Order, units: Units)",
      "V128"
    )
  ).foreach: (label, original, replacement, expected) =>
    test(s"reject $label"):
      supply.map: input =>
        val errors = Samples.plan(input.replace(original, replacement)).swap.getOrElse(fail(label))
        assert(errors.exists(_.code == expected), errors)

  List(
    (
      "wrong opening balance",
      "units = total",
      "units = 1",
      "Must open",
      "New case / Shop.Accept(order=sampleOrder1, total=2)"
    ),
    (
      "a duplicate report",
      "left < units",
      "left <= units",
      "strictly smaller",
      "units=1) / Depot.Progress(order=sampleOrder1, units=1)"
    ),
    (
      "a report for a different order",
      "ref == order and left < units",
      "left < units",
      "strictly smaller",
      "units=2) / Depot.Progress(order=sampleOrder2, units=1)"
    ),
    (
      "a dropped update",
      "units = left",
      "units = units",
      "Keep this state",
      "units=2) / Depot.Progress(order=sampleOrder1, units=1)"
    ),
    (
      "rewriting the total",
      "total, units = left",
      "total = left, units = left",
      "Keep this state",
      "units=3) / Depot.Progress(order=sampleOrder1, units=2)"
    ),
    (
      "reopening a cancelled request",
      "-> Stopping(order, total, units = left)",
      "-> Open(order, total, units = left)",
      "Keep this state",
      "Stopping(order=sampleOrder1, total=1, units=2) / Depot.Progress"
    ),
    (
      "premature completion",
      "sent == units",
      "sent <= units",
      "Reject this receipt",
      "units=2) / Depot.Completed(order=sampleOrder1, units=1)"
    ),
    (
      "closing without evidence",
      "-> Delivered(order, total, units)",
      "-> Restored(order, total, units)",
      "Enter Delivered",
      "units=1) / Depot.Completed(order=sampleOrder1, units=1)"
    ),
    (
      "accepting stale cancellation",
      "left == units",
      "left >= units",
      "Reject a cancellation",
      "units=1) / Depot.Stopped(order=sampleOrder1, units=2)"
    ),
    (
      "cancelling before confirmation",
      "-> Stopping(order, total, units) emit",
      "-> Returning(order, total, units) emit",
      "unchanged",
      "Open(order=sampleOrder1, total=1, units=1) / Shop.Stop"
    ),
    (
      "faking fulfillment on cancellation",
      "-> Returning(order, total, units)",
      "-> Delivered(order, total, units)",
      "Enter Returning",
      "units=1) / Depot.Stopped(order=sampleOrder1, units=1)"
    ),
    (
      "opening the original amount as credit",
      "-> Returning(order, total, units)",
      "-> Returning(order, total, units = total)",
      "Enter Returning",
      "units=2) / Depot.Stopped(order=sampleOrder1, units=2)"
    ),
    (
      "a mismatched credit",
      "restored == units",
      "restored >= units",
      "Reject compensation",
      "units=1) / Ledger.Credited(order=sampleOrder1, units=2)"
    ),
    (
      "ignoring credit evidence",
      "-> Restored(order, total, units)",
      "-> reject Never",
      "Enter Restored",
      "units=1) / Ledger.Credited(order=sampleOrder1, units=1)"
    ),
    (
      "rewriting the credit record",
      "-> Restored(order, total, units)",
      "-> Restored(order, total, units = total)",
      "Enter Restored",
      "units=2) / Ledger.Credited(order=sampleOrder1, units=2)"
    ),
    (
      "erasing a settled credit",
      "otherwise reject",
      "in Restored(order, total, units) { on Shop.Stop -> Delivered(order, total, units) } otherwise reject",
      "evidence",
      "Restored(order=sampleOrder1, total=1, units=1) / Shop.Stop"
    ),
    (
      "rewriting the settled quantity",
      "otherwise reject",
      "in Restored(order, total, units) { on Shop.Stop -> Restored(order, total, units = total) } otherwise reject",
      "Preserve the terms",
      "Restored(order=sampleOrder1, total=1, units=2) / Shop.Stop"
    ),
    (
      "accepting duplicate credit",
      "otherwise reject",
      "in Restored(order, total, units) { on Ledger.Credited(order as ref, units as restored) -> Restored(order, total, units) } otherwise reject",
      "without outstanding",
      "Restored(order=sampleOrder1, total=1, units=1) / Ledger.Credited"
    )
  ).foreach: (label, original, replacement, message, witness) =>
    test(s"give a concrete counterexample for $label"):
      supply.map: input =>
        val errors = Samples.check(input.replace(original, replacement)).swap.getOrElse(fail(label))
        assert(
          errors.exists(p =>
            p.code == "V210" && p.hint.contains(message) && p.hint.contains(witness.replace(
              " / ",
              "\n  Event     "
            ))
          ),
          errors
        )

  test("the default rejection cannot hide missing progress or compensation handlers"):
    supply.map: input =>
      val without =
        input.replaceAll("(?m)^    on (Depot.Progress|Ledger.Credited).*\\n      -> .*\\n", "")
          .replace(
            "in Returning(order, total, units) {",
            "in Returning(order, total, units) { on Shop.Stop -> reject Invalid"
          )
      val errors = Samples.check(without).swap.getOrElse(fail("Accepted missing handlers"))
      for event <- List("Depot.Progress", "Ledger.Credited") do
        assert(errors.exists(p => p.code == "V210" && p.hint.contains(event)), errors)

  test("confirmation transfers exactly the last reported quantity and the original terms"):
    Main.execute(List("run", "examples/orders/v2.vow")).map: response =>
      assertEquals(response.status, 0, response.ascii)
      val steps = response.ascii.linesIterator.filter(_.contains(" | pending ")).toVector
      assertEquals(steps.size, 17)
      val owed = steps.map(_.split("pending ").last)
      assertEquals(owed.slice(6, 8), Vector.fill(2)("Ship(order=@A, units=5, total=12)"))
      assertEquals(owed.slice(8, 12), Vector.fill(4)("Restore(order=@A, units=5, total=12)"))
      assertEquals(owed.count(_ == "none"), 4)
      assertEquals(response.ascii.linesIterator.count(_.contains("emit Accounts.Restore")), 1)

  test("cancellation without a remedy enters Released and clears the pending commitment"):
    Samples.read("examples/deliveries/v1.vow").map: code =>
      val spec =
        code.replace("source Desk =", "source Owner = Release(parcel: Parcel) source Desk =")
          .replace("state Waiting", "state Released(parcel: Parcel, due: Time) | Waiting")
          .replace(
            "in Review(parcel, due) {",
            "in Review(parcel, due) { on Owner.Release(parcel as ref) when parcel == ref -> Released(parcel, due)"
          )
          .replace("  }\n}", "  }\n  cancel in Review on Owner.Release into Released\n}")
      val history =
        "Desk.Accept(parcel = @A, due = 1ms) Clock.Tick(now = 2ms) Owner.Release(parcel = @A)"
      val result = accept(Scenario.run(checked(spec), Some(accept(Parser.events(history))), 10))
      assert(
        result.contains("-> Released(parcel=@A, due=1ms)") && result.endsWith("pending none"),
        result
      )

  test("partial terms can be issued from stored data and keep language keywords as fields"):
    supply.map: input =>
      val code = input.replace(" | Stop\n", " | Confirm | Stop\n")
        .replace("state Open", "state Draft(order: Order, total: Units) | Open")
        .replace(
          "Accept(order, total) -> Open(order, total, units = total)",
          "Accept(order, total) -> Draft(order, total) in Draft(order, total) { on Shop.Confirm -> Open(order, total, units = total) }"
        )
        .replace("issue on Shop.Accept", "issue in Draft on Shop.Confirm")
        .replace("units", "remaining").replace("total", "partial")
      val plan = checked(code).plan
      assertEquals(plan.commitmentCount, 2)
      val details = Inspect(plan)
      assert(
        details.contains("remaining remaining from partial") && details.contains(remedy),
        details
      )

  test("a declaration-only change to compensation breaks an ordinary comparison"):
    supply.map: code =>
      val next =
        code.replace("version 1", "version 2").replace("compensate Restore ", "compensate Reissue ")
      val report = Compare(checked(code), checked(next), Verify.DefaultBudget).fold(
        p => fail(p.message),
        identity
      )
      assert(report.broken && report.render.contains("compensation duty"), report)

  List(
    (
      "partial report",
      "Depot.Progress",
      "Vendor.Progress",
      "source Depot.Progress(order, units) -> Vendor.Progress(order, units)"
    ),
    (
      "compensation duty",
      "Ledger",
      "Substitute",
      "source Ledger.Credited(order, units) -> Substitute.Credited(order, units)"
    ),
    (
      "cancellation authority",
      "Depot.Stopped",
      "Vendor.Stopped",
      "source Depot.Stopped(order, units) -> Vendor.Stopped(order, units)"
    ),
    (
      "fulfillment record",
      "",
      "",
      "state Delivered(order, total, units) -> Delivered(order, total = units, units = total)"
    ),
    (
      "cancellation authority",
      "",
      "",
      "state Returning(order, total, units) -> Returning(order, total = units, units = total)"
    ),
    (
      "compensation duty",
      "",
      "",
      "state Restored(order, total, units) -> Restored(order, total = units, units = total)"
    )
  ).foreach: (message, oldName, newName, rule) =>
    test(s"block a changed $message through $rule"):
      supply.map: input =>
        val updated = input.replace("version 1", "version 2")
        val candidate = oldName match
          case "Depot.Progress" => updated.replace(
              "source Depot = Progress(order: Order, units: Units)\n             |",
              "source Vendor = Progress(order: Order, units: Units) source Depot ="
            ).replace(oldName, newName)
          case "Depot.Stopped" => updated.replace(
              "| Stopped(order: Order, units: Units)",
              "source Vendor = Stopped(order: Order, units: Units)"
            ).replace(oldName, newName)
          case "Ledger" => updated.replace(oldName, newName)
          case _        => updated
        val migration = accept(Parser.migration(s"$mapping { $rule }"))
        val result = accept(Migration.check(
          checked(input),
          checked(candidate),
          migration,
          Verify.DefaultBudget
        ))
        assert(result.converter.isEmpty && result.report.render.contains(message), result.report)
