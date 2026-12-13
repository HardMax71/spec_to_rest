package vowfox.lint

import munit.CatsEffectSuite
import vowfox.lint.testutil.SpecFixtures

class TypeMismatchTest extends CatsEffectSuite:

  test("L01 catches obvious literal mixups (and 5, + true, >= \"zero\")"):
    SpecFixtures.loadLintIR("l01_type_mismatch_bad").map: ir =>
      val diags = TypeMismatch.run(ir)
      assert(diags.nonEmpty, "expected at least one type-mismatch diagnostic")
      assert(diags.forall(_.code == "L01"), diags)
      assert(diags.forall(_.level == LintLevel.Error), diags)
      val msgs = diags.map(_.message)
      assert(msgs.exists(_.contains("logical 'and'")), msgs)
      assert(msgs.exists(_.contains("arithmetic '+'")), msgs)
      assert(msgs.exists(_.contains("comparison '>'")), msgs)

  test("L01 silent on the all-lints-pass fixture"):
    SpecFixtures.loadLintIR("passing").map: ir =>
      assertEquals(TypeMismatch.run(ir), Nil)

  test("L01 silent on url_shortener regression fence"):
    SpecFixtures.loadIR("url_shortener").map: ir =>
      assertEquals(TypeMismatch.run(ir), Nil)

  List("closure(routes, 1)", "closure(endpoints, start)", "closure(routes)", "closure(start,start)")
    .foreach: call =>
      test(s"invalid relation closure: $call"):
        val source =
          s"""service Library {
           |  entity Branch {}
           |  entity Book {}
           |  state { start: Branch routes: Branch -> set Branch endpoints: Branch -> one Book }
           |  invariant invalid: start in $call
           |}""".stripMargin
        SpecFixtures.buildFromSource("closure", source).map: ir =>
          assert(TypeMismatch.run(ir).exists(_.message.contains("closure")))
