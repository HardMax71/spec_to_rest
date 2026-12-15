package vow.driver

import munit.CatsEffectSuite
import vow.Compare
import vow.Inspect
import vow.Migration
import vow.Problem
import vow.Scenario
import vow.Verify
import vow.syntax.Parser

class DeadlineTest extends CatsEffectSuite:
  private val delivery = Samples.read("examples/deliveries/v1.vow")
  private val mapping  = "edition 1 module Dispatch.Parcels version 1 -> 2 process Delivery"

  private def accept[A](result: Either[List[Problem], A]): A =
    result.fold(errors => fail(errors.mkString(", ")), identity)

  private def exclusive(code: String): String =
    code.replace("inclusive", "exclusive").replace("now > due", "now >= due")
      .replace("occurred <= due", "occurred < due").replace("occurred > due", "occurred >= due")

  private def simulate(code: String, history: String): String =
    val trace = accept(Parser.events(history))
    accept(Scenario.run(accept(Samples.check(code)), Some(trace), 100))

  List(
    ("inclusive", "reject NotApplicable", "Delivered"),
    ("exclusive", "Review", "DeliveredLate")
  ).foreach: (boundary, tick, settlement) =>
    test(s"$boundary at the last millisecond is consistent for checks and receipts"):
      delivery.map: code =>
        val input = if boundary == "inclusive" then code else exclusive(code)
        val time  = "9223372036854775807ms"
        val history = s"Desk.Accept(parcel = @A, due = $time) Clock.Tick(now = $time) " +
          s"Courier.Signed(parcel = @A, occurred = $time, observed = $time)"
        val result = simulate(input, history)
        assert(result.contains(s"-> $tick"), result)
        assert(result.contains(s"-> $settlement(parcel=@A, due=$time, occurred=$time)"), result)
        assert(result.endsWith("pending none"), result)

  test("out-of-order clock readings cannot undo escalation or change the receipt policy"):
    delivery.map: code =>
      val history = "Desk.Accept(parcel = @A, due = 3ms) Clock.Tick(now = 5ms) " +
        "Clock.Tick(now = 0ms) Clock.Tick(now = 6ms) " +
        "Courier.Signed(parcel = @A, occurred = 2ms, observed = 9ms)"
      val result = simulate(code, history)
      assertEquals(result.linesIterator.count(_.contains("emit Support.Trace")), 1)
      assertEquals(result.linesIterator.count(_.contains("pending Deliver(parcel=@A, due=3ms)")), 4)
      assert(result.contains("-> Delivered(parcel=@A, due=3ms, occurred=2ms)"), result)

  test("deadline words remain usable field names"):
    delivery.map: code =>
      val input =
        code.replace("now", "at").replace("occurred", "late").replace("observed", "instant")
      val inspected = Inspect(accept(Samples.check(input)).plan)
      assert(inspected.contains("instant Time"), inspected)
      assert(
        inspected.contains("at at overdue Review | receipt at late timely Delivered"),
        inspected
      )

  List(
    ("an untyped number", "now > due", "now > 0", "V129"),
    ("a fixed time in a guard", "now > due", "now > 1ms", "V129"),
    (
      "a fixed time in a decision",
      "-> Waiting(parcel, due)",
      "-> Waiting(parcel, due = 1ms)",
      "V129"
    ),
    ("a key as a deadline", "instant Time", "key Time", "V130"),
    ("a missing check field", "at now", "at unknown", "V130"),
    (
      "a second clock type",
      "source Clock = Tick(now: Time)",
      "instant Other source Clock = Tick(now: Other)",
      "V110"
    ),
    ("the wrong overdue state", "overdue Review", "overdue Delivered", "V130"),
    ("a single outcome", "late DeliveredLate", "late Delivered", "V130"),
    ("an unsettled outcome", "timely Delivered", "timely Waiting", "V130"),
    ("a missing receipt field", "at occurred", "at unknown", "V130"),
    (
      "an outcome missing its timestamp",
      "Delivered(parcel: Parcel, due: Time, occurred: Time)",
      "Delivered(parcel: Parcel, due: Time)",
      "V130"
    ),
    ("a shared trigger and clock", "on Clock.Tick at now", "on Desk.Accept at due", "V130"),
    ("a duplicate deadline", "keep parcel", "keep parcel, due", "V101")
  ).foreach: (label, original, replacement, code) =>
    test(s"reject $label"):
      delivery.map: input =>
        val errors = Samples.plan(input.replace(original, replacement)).swap.getOrElse(fail(label))
        assert(errors.exists(_.code == code), errors)

  List("due = 1", "due = 9223372036854775808ms", "parcel = 1ms").foreach: bad =>
    test(s"reject a malformed timestamp in a history with $bad"):
      delivery.map: code =>
        val input   = if bad.startsWith("due") then s"parcel = @A, $bad" else s"$bad, due = 1ms"
        val history = accept(Parser.events(s"Desk.Accept($input)"))
        val result  = Scenario.run(accept(Samples.check(code)), Some(history), 10)
        assert(result.left.exists(_.exists(_.code == "V129")), result)

  List(
    ("early escalation", "now > due", "now >= due", "Reject a check"),
    (
      "no escalation",
      "on Clock.Tick(now) when now > due",
      "on Clock.Tick(now) when now < due",
      "first check"
    ),
    ("rescheduling", "-> Review(parcel, due)", "-> Review(parcel, due = now)", "unchanged"),
    ("misclassifying a receipt", "and occurred", "and observed", "Settle in"),
    (
      "misrecording its timestamp",
      "-> Delivered(parcel, due, occurred)",
      "-> Delivered(parcel, due, occurred = observed)",
      "original terms"
    ),
    (
      "reissuing an alert",
      "in Review(parcel, due) {",
      "in Review(parcel, due) { on Clock.Tick(now) -> Review(parcel, due)",
      "Reject a check"
    ),
    ("opening overdue", "-> Waiting(parcel, due)", "-> Review(parcel, due)", "can mark"),
    (
      "reversing escalation",
      "in Review(parcel, due) {",
      "in Review(parcel, due) { on Desk.Reset -> Waiting(parcel, due)",
      "can mark"
    ),
    (
      "rewriting saved evidence",
      "otherwise reject",
      "in Delivered(parcel, due, occurred) { on Desk.Reset -> Delivered(parcel, due, occurred = due) } otherwise reject",
      "Preserve"
    )
  ).foreach: (label, original, replacement, hint) =>
    test(s"give a concrete counterexample for $label"):
      delivery.map: code =>
        val source = if replacement.contains("Desk.Reset") then
          code.replace("source Desk = ", "source Desk = Reset | ")
        else code
        val errors =
          Samples.check(source.replace(original, replacement)).swap.getOrElse(fail(label))
        assert(
          errors.exists(p =>
            p.code == "V210" && p.hint.contains(hint) && p.hint.matches("(?s).*[0-9]+ms.*")
          ),
          errors
        )

  test("a pending state with no clock handler must still escalate"):
    delivery.map: code =>
      val input = code.replace("state Waiting", "state Other(parcel: Parcel, due: Time) | Waiting")
        .replace("pending Waiting", "pending Other | Waiting")
      val errors = Samples.check(input).swap.getOrElse(fail("Accepted a stranded deadline"))
      assert(
        errors.exists(p =>
          p.code == "V210" && p.hint.contains("Other(") && p.hint.contains("first check")
        ),
        errors
      )

  private def upgrade(old: Verify.Checked, next: Verify.Checked, rules: String): Migration.Result =
    val spec = accept(Parser.migration(s"$mapping { $rules }"))
    accept(Migration.check(old, next, spec, Verify.DefaultBudget))

  test("an identical rule with a different clock authority cannot silently take over"):
    delivery.map: code =>
      val old = accept(Samples.check(code))
      val next =
        accept(Samples.check(code.replace("version 1", "version 2").replace("Clock", "Vendor")))
      val result = upgrade(old, next, "source Clock.Tick(now) -> Vendor.Tick(now)")
      assert(
        result.converter.isEmpty && result.report.render.contains("clock event Clock.Tick"),
        result.report
      )

  test("a migration cannot supply a fixed timestamp"):
    delivery.map: code =>
      val old  = accept(Samples.check(code))
      val next = accept(Samples.check(code.replace("version 1", "version 2")))
      val spec =
        accept(Parser.migration(s"$mapping { source Clock.Tick(now) -> Clock.Tick(now = 1ms) }"))
      val result = Migration.check(old, next, spec, Verify.DefaultBudget)
      assert(result.left.exists(_.exists(_.code == "V129")), result)

  test("a policy change breaks compatibility even if both versions pass separately"):
    delivery.map: code =>
      val old    = accept(Samples.check(code))
      val next   = accept(Samples.check(exclusive(code.replace("version 1", "version 2"))))
      val report = Compare(old, next, Verify.DefaultBudget).fold(p => fail(p.message), identity)
      assert(report.broken && report.render.contains("Commitment 'Deliver' failed."), report)
      val result = upgrade(old, next, "")
      assert(result.converter.isEmpty && result.report.render.contains("deadline"), result.report)

  List(
    "source Courier.Signed(parcel, occurred, observed) -> Courier.Signed(parcel, occurred = observed, observed = occurred)",
    "state Delivered(parcel, due, occurred) -> Delivered(parcel, due = occurred, occurred = due)",
    "state DeliveredLate(parcel, due, occurred) -> Delivered(parcel, due, occurred) " +
      "state Delivered(parcel, due, occurred) -> DeliveredLate(parcel, due, occurred)",
    "state Waiting(parcel, due) -> Review(parcel, due) state Review(parcel, due) -> Waiting(parcel, due)"
  ).foreach: rule =>
    test(s"reject changing historical meaning via $rule"):
      delivery.map: code =>
        val old    = accept(Samples.check(code))
        val next   = accept(Samples.check(code.replace("version 1", "version 2")))
        val result = upgrade(old, next, rule)
        assert(
          result.converter.isEmpty && result.report.render.contains("Commitment 'Deliver' failed."),
          result.report
        )
