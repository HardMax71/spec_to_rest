package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Migration
import vow.Problem
import vow.Scenario
import vow.Verify
import vow.syntax.Parser

class MathTest extends CatsEffectSuite:
  private val packing = Samples.read("examples/packing/v2.vow")
  private val small = """edition 1 module Counter version 1
    |key Job
    |type Count = Int[0..9]
    |source Desk = Start(n: Count)
    |process Counter by Job {
    |  state Result(n: Count)
    |  start Desk.Start(n) -> Result(n)
    |  otherwise reject No
    |}""".stripMargin

  private def accept[A](result: Either[List[Problem], A]): A =
    result.fold(errors => fail(errors.toString), identity)

  List(
    ("0.00..0.10", "0.0..0.10", "V134"),
    ("0.00..0.10", "0.00..21474836.48", "V134"),
    ("fee < 0.10", "fee < 0.1", "V102"),
    ("fee = 0.09", "fee = 0.11", "V111"),
    ("fee + 0.01", "fee * 0.01", "V136"),
    ("fee + 0.01", "fee + 0.02", "V211"),
    ("fee + 0.01", "fee - 0.01", "V211"),
    ("fee + 0.01", "fee + units", "V110"),
    ("[Gift]", "[Gift,Return]", "V135"),
    ("[Gift]", "[Blue]", "V135"),
    ("[Print, Wrap]", "[Print, Wrap, Print]", "V135"),
    ("Print, 2]", "Print, 0]", "V135"),
    ("[Gift]", "[]", "V208"),
    ("units = 4", "units = 3 + 1", "V114")
  ).foreach: (original, replacement, reason) =>
    test(s"reject $replacement in place of $original"):
      packing.map: text =>
        val errors =
          Samples.check(text.replaceFirst(java.util.regex.Pattern.quote(original), replacement))
            .swap.getOrElse(fail("unchecked change"))
        assert(errors.exists(_.code == reason), errors)

  test("both optional values and ordered, repeated list items survive replay"):
    packing.map: text =>
      val input = accept(
        Parser.events("Desk.Open(units = 3,label=[],steps=[Print,Print]) Meter.Read(fee = 0.00)")
      )
      val output = accept(Scenario.run(accept(Samples.check(text)), Some(input), 20))
      assert(output.contains("route=Desk"), output)
      assert(output.contains("Prepare(label=[], steps=[Print,Print])"), output)
      assert(output.contains("Charge(fee=0.01)"), output)

  test("arithmetic cannot use comparison representatives or wrap a 32-bit product"):
    IO:
      val overflow = small.replace("0..9", "2147483646..2147483647").replace(
        "-> Result(n)",
        "-> Result(n = n * n)"
      )
      val errors = Samples.check(overflow).swap.getOrElse(fail("overflow"))
      assert(errors.exists(p => p.code == "V211" && p.hint.contains("4611686009837453316")), errors)

  test("a large calculation fails before materializing its range"):
    IO:
      val wide =
        small.replace("0..9", "0..2147483647").replace("-> Result(n)", "-> Result(n = n + 1)")
      val errors = Samples.check(wide).swap.getOrElse(fail("budget"))
      assert(errors.exists(p => p.code == "V202" && p.message.contains("2147483648")), errors)

  test("the collection product is budgeted before generating any lists"):
    packing.map: text =>
      val plan    = accept(Samples.plan(text.replace("Print, 2]", "Print, 32]")))
      val checked = accept(Verify(plan))
      assert(!checked.proved && checked.unresolved.exists(_.code == "V202"))

  private def upgrade(newRule: String, mapping: String) =
    val next = small.replace("version 1", "version 2").replace("0..9", "0..18")
      .replace("Result(n: Count)", "Result(n: Count, qty: Count)")
      .replace("-> Result(n)", s"-> Result(n,qty = $newRule)")
    val spec = accept(Parser.migration(
      s"edition 1 module Counter version 1 -> 2 process Counter { state Result(n) -> Result(n,qty = $mapping) }"
    ))
    Migration.check(
      accept(Samples.check(small)),
      accept(Samples.check(next)),
      spec,
      Verify.DefaultBudget
    )

  test("migration rejects an unsafe extra field even if no state is loaded"):
    IO:
      val errors = upgrade("n", "n * n").swap.getOrElse(fail("overflow"))
      assert(errors.exists(_.code == "V310"), errors)

  test("mapping constants must split comparison intervals"):
    IO:
      val change = accept(upgrade("n", "if n == 7 then 0 else n"))
      assert(change.report.broken && change.report.render.contains("n=7"), change.report)

  test("a conditional default preserves its branch on both paths"):
    IO:
      val value  = "if n == 7 then 0 else n"
      val result = accept(upgrade(value, value))
      val code   = result.converter.getOrElse(fail(result.report.render)).source
      assert(
        code.contains("if saved.n == 7 then Current.Count(0) else Current.Count(saved.n)"),
        code
      )
