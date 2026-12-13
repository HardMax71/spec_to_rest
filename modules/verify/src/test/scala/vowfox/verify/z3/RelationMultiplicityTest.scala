package vowfox.verify.z3

import munit.CatsEffectSuite
import vowfox.parser.testutil.SpecFixtures
import vowfox.verify.CheckKind
import vowfox.verify.CheckOutcome
import vowfox.verify.Consistency
import vowfox.verify.VerificationConfig

class RelationMultiplicityTest extends CatsEffectSuite:

  private def check(relation: String, clause: String, kind: CheckKind, expected: CheckOutcome) =
    val source = s"""service Library {
                    |  type Positive = Int where value > 0
                    |  state { picks: $relation }
                    |  $clause
                    |}""".stripMargin
    SpecFixtures.buildFromSource("relation-multiplicity", source).flatMap: ir =>
      Consistency.runConsistencyChecks(ir, VerificationConfig.Default).map: report =>
        val result = report.checks.find(_.kind == kind)
        assertEquals(result.map(_.status), Some(expected), report.checks.toString)

  List(("one", true, false), ("lone", false, false), ("some", true, true), ("set", false, true)).foreach:
    (mult, required, many) =>
      val relation = s"Int -> $mult Int"
      val absent   = if required then CheckOutcome.Unsat else CheckOutcome.Sat
      test(s"$mult checks the domain in the initial state"):
        check(relation, "invariant missing: not (1 in picks)", CheckKind.Global, absent)

      test(s"$mult checks removal of the final link in the next state"):
        check(
          relation,
          """operation Remove {
                          |  requires: 1 in picks
                          |  ensures: not (1 in picks')
                          |}""".stripMargin,
          CheckKind.Feasibility,
          absent
        )

      test(s"$mult enforces the upper bound per key"):
        val claim =
          if many then "2 in picks[1] and 3 in picks[1]" else "picks[1] = 2 and picks[1] = 3"
        check(
          relation,
          s"invariant pair: $claim",
          CheckKind.Global,
          if many then CheckOutcome.Sat else CheckOutcome.Unsat
        )

  List("some", "set").foreach: mult =>
    test(s"$mult rejects a nonempty image outside the domain"):
      check(
        s"Int -> $mult Int",
        "invariant missing: not (1 in picks) and 2 in picks[1]",
        CheckKind.Global,
        CheckOutcome.Unsat
      )

    test(s"$mult checks refinements on each target"):
      check(
        s"Int -> $mult Positive",
        "invariant invalid: 0 in picks[1]",
        CheckKind.Global,
        CheckOutcome.Unsat
      )

  test("totality only requires valid keys"):
    check(
      "Positive -> one Int",
      "invariant valid: not (0 in picks) and 1 in picks",
      CheckKind.Global,
      CheckOutcome.Sat
    )
