package vowfox.verify

import munit.CatsEffectSuite
import vowfox.parser.testutil.SpecFixtures

class RealizabilityTest extends CatsEffectSuite:

  private def check(source: String) =
    SpecFixtures.buildFromSource("result", source).flatMap: ir =>
      Consistency.runConsistencyChecks(ir, VerificationConfig.Default.copy(captureCore = true))

  List("", "invariant nonnegative: n >= 0").foreach: invariant =>
    test(s"contradictory postconditions are rejected with '$invariant'"):
      val spec = s"""service Counter {
          |  state { n: Int }
          |  $invariant
          |  operation SetCounter {
          |    input: amount: Int
          |    requires: amount >= 0
          |    ensures:
          |      n' = 0
          |      n' = 1
          |  }
          |}""".stripMargin
      check(spec).map: report =>
        val result =
          report.checks.find(_.id == "SetCounter.realizable").getOrElse(fail("missing result"))
        assertEquals(report.outcome, VerificationOutcome.Violation)
        assertEquals(result.status, CheckOutcome.Unsat)
        val diagnostic = result.diagnostic.getOrElse(fail("missing diagnostic"))
        assertEquals(diagnostic.category, DiagnosticCategory.MissingResult)
        assertEquals(
          diagnostic.relatedSpans.map(_.note),
          List("postcondition 1: (n' = 0)", "postcondition 2: (n' = 1)")
        )

  List(("amount >= 0", false), ("amount > 0", true)).foreach: (pre, legal) =>
    test(s"the output must meet its type for every input satisfying $pre"):
      val spec = s"""service Counter {
          |  type Positive = Int where value > 0
          |  operation Read {
          |    input: amount: Int
          |    output: result: Positive
          |    requires: $pre
          |    ensures: result = amount
          |  }
          |}""".stripMargin
      check(spec).map: report =>
        assertEquals(report.ok, legal)
        val result =
          report.checks.find(_.kind == CheckKind.Realizability).getOrElse(fail("missing result"))
        if !legal then
          val example = result.diagnostic.flatMap(_.counterexample).getOrElse(fail("missing input"))
          assertEquals(example.inputs.map(i => (i.name, i.value.display)), List(("amount", "0")))

  test("pre-state values stay free while output and modified state are quantified"):
    val spec = """service Counter {
          |  state { n: Int }
          |  operation Read {
          |    output: result: Int
          |    requires: n >= 0
          |    ensures:
          |      n' = n
          |      result = n'
          |      result > 0
          |  }
          |}""".stripMargin
    check(spec).map: report =>
      val ex = report.checks.flatMap(_.diagnostic).flatMap(_.counterexample)
      assertEquals(ex.flatMap(_.stateConstants).map(_.value.display), List("0"))

  test("post-state facts can prevent a result when a field is unchanged"):
    val spec = """service Counter {
          |  state { n: Int other: Int }
          |  fact equal: n = other
          |  operation Inc {
          |    requires: true
          |    ensures: n' = n + 1
          |  }
          |}""".stripMargin
    check(spec).map: report =>
      assertEquals(
        report.checks.filter(_.status == CheckOutcome.Unsat).map(_.id),
        List("Inc.realizable")
      )

  test("an impossible output-free operation is rejected without invariants"):
    val spec = """service Ping { operation Run { requires: true ensures: false } }"""
    check(spec).map: report =>
      assertEquals(
        report.checks.filter(_.status == CheckOutcome.Unsat).map(_.id),
        List("Run.realizable")
      )

  test("multi-field updates allocate one final record satisfying its entity invariant"):
    val spec = """service Copies {
          |  entity Copy { id: Int left: Int right: Int invariant: left = right }
          |  state { copies: Int -> lone Copy }
          |  operation Move {
          |    input: id: Int
          |    output: copy: Copy
          |    requires: id in copies
          |    ensures:
          |      copy = copies[id] with { left = copies[id].left + 1, right = copies[id].right + 1 }
          |      copies' = copies + {id -> copy}
          |  }
          |}""".stripMargin
    for
      report  <- check(spec)
      invalid <- check(spec.replace("right = copies[id].right + 1", "right = copies[id].right + 2"))
    yield
      val result =
        report.checks.find(_.kind == CheckKind.Feasibility).getOrElse(fail("missing witness check"))
      assertEquals(result.status, CheckOutcome.Sat)
      assertEquals(result.tool, VerifierTool.Z3)
      assert(result.detail.exists(_.contains("unsupported")))
      assertEquals(
        invalid.checks.find(_.kind == CheckKind.Feasibility).map(_.status),
        Some(CheckOutcome.Unsat)
      )

  test("distinct string literals constrain the model outside the result quantifier"):
    val spec = """service Library {
          |  operation Choose {
          |    output: result: String
          |    requires: true
          |    ensures: result = "fiction"
          |             result != "history"
          |  }
          |}""".stripMargin
    check(spec).map: report =>
      assertEquals(
        report.checks.find(_.kind == CheckKind.Realizability).map(_.status),
        Some(CheckOutcome.Sat)
      )

  List("state_n_post", "result_0", "output_Choose_answer").foreach: name =>
    test(s"a nested binder named $name cannot capture the result"):
      val spec = s"""service Counter {
          |  state { n: Int }
          |  operation Choose {
          |    output: answer: Int
          |    requires: true
          |    ensures:
          |      n' = answer
          |      all $name in {0, 1} | n' = $name
          |  }
          |}""".stripMargin
      check(spec).map: report =>
        val result =
          report.checks.find(_.kind == CheckKind.Realizability).getOrElse(fail(report.toString))
        assertEquals(result.status, CheckOutcome.Unsat)
