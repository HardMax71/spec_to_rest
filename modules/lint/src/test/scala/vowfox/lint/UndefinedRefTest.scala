package vowfox.lint

import munit.CatsEffectSuite
import vowfox.lint.testutil.SpecFixtures

class UndefinedRefTest extends CatsEffectSuite:

  test("L02 catches misspelled state-field references"):
    SpecFixtures.loadLintIR("l02_undefined_ref_bad").map: ir =>
      val diags = UndefinedRef.run(ir)
      val names = diags.map(_.message)
      assert(diags.forall(_.code == "L02"), diags)
      assert(diags.forall(_.level == LintLevel.Error), diags)
      assert(names.exists(_.contains("ammount")), names)
      assert(names.exists(_.contains("cnt")), names)

  test("L02 silent on the all-lints-pass fixture"):
    SpecFixtures.loadLintIR("passing").map: ir =>
      assertEquals(UndefinedRef.run(ir), Nil)

  test("L02 silent on url_shortener regression fence"):
    SpecFixtures.loadIR("url_shortener").map: ir =>
      assertEquals(UndefinedRef.run(ir), Nil)

  test("L02 flags undefined identifier in callee position"):
    val src =
      """service CalleeTypo {
        |  state { count: Int }
        |  operation Touch {
        |    requires:
        |      missingFn(count)
        |    ensures:
        |      count' = count
        |  }
        |}""".stripMargin
    SpecFixtures.buildFromSource("CalleeTypo", src).map: ir =>
      val diags = UndefinedRef.run(ir)
      assert(diags.exists(_.message.contains("missingFn")), diags.map(_.message))

  test("a call in a fact cannot introduce an implicit helper into service scope"):
    val src =
      """service MissingHelper {
        |  state { n: Int }
        |  fact inBounds: missing(n)
        |  invariant alsoInBounds: missing(n)
        |}""".stripMargin
    SpecFixtures.buildFromSource("MissingHelper", src).map: ir =>
      val diags = UndefinedRef.run(ir)
      assertEquals(diags.count(_.message.contains("missing")), 2)

  test("L02 walks transition `when` guards"):
    val src =
      """service TransitionGuard {
        |  enum Status {
        |    OPEN,
        |    CLOSED
        |  }
        |  entity Thing {
        |    id: Int
        |    status: Status
        |  }
        |  state { x: Int }
        |  transition Lifecycle {
        |    entity: Thing
        |    field: status
        |    OPEN -> CLOSED via Close when missingGuard(x)
        |  }
        |  operation Close {
        |    requires: true
        |    ensures: x' = x
        |  }
        |  invariant nonNeg: x >= 0
        |}""".stripMargin
    SpecFixtures.buildFromSource("TransitionGuard", src).map: ir =>
      val diags = UndefinedRef.run(ir)
      assert(diags.exists(_.message.contains("missingGuard")), diags.map(_.message))

  test(
    "a guard sees its via operation inputs and entity fields, excluding outputs and other inputs"
  ):
    val source =
      """service Shelf {
        |  enum Status { OPEN, CLOSED }
        |  entity Book { id: Int status: Status }
        |  transition Lifecycle {
        |    entity: Book
        |    field: status
        |    OPEN -> CLOSED via Close when requested = id and other = result
        |  }
        |  operation Close {
        |    input: requested: Int
        |    output: result: Int
        |    ensures: result = requested
        |  }
        |  operation Read {
        |    input: other: Int
        |    requires: other > 0
        |  }
        |}""".stripMargin
    SpecFixtures.buildFromSource("GuardScope", source).map: ir =>
      assertEquals(
        UndefinedRef.run(ir).map(_.message),
        List("undefined identifier 'other'", "undefined identifier 'result'")
      )
