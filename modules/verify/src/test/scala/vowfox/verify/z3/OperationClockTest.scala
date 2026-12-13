package vowfox.verify.z3

import munit.CatsEffectSuite
import vowfox.parser.testutil.SpecFixtures
import vowfox.verify.CheckKind
import vowfox.verify.CheckOutcome
import vowfox.verify.Consistency
import vowfox.verify.VerificationConfig

class OperationClockTest extends CatsEffectSuite:

  List(
    ("now() != now()", CheckOutcome.Unsat),
    ("now() < previous", CheckOutcome.Sat),
    ("now() = previous", CheckOutcome.Sat),
    ("now() > previous", CheckOutcome.Sat)
  ).foreach: (clause, expected) =>
    test(s"the solver samples one unconstrained epoch per operation for $clause"):
      val source = s"""service Library {
                        |  state { previous: DateTime }
                        |  operation Stamp {
                        |    requires: $clause
                        |    ensures: previous' = now()
                        |  }
                        |}""".stripMargin
      SpecFixtures.buildFromSource("clock", source).flatMap: ir =>
        Consistency.runConsistencyChecks(ir, VerificationConfig.Default).map: report =>
          val check =
            report.checks.find(_.kind == CheckKind.Requires).getOrElse(fail("missing requires"))
          assertEquals(check.status, expected, check.detail.toString)

  List(("=", CheckOutcome.Sat), ("!=", CheckOutcome.Unsat)).foreach: (comparison, expected) =>
    test(s"the clock sample is shared between requires and ensures for $comparison"):
      val source = s"""service Library {
                      |  state { previous: DateTime entries: Int -> lone Int }
                      |  operation Stamp {
                      |    requires: previous = now()
                      |    ensures:
                      |      previous' = now()
                      |      previous' $comparison previous
                      |  }
                      |}""".stripMargin
      SpecFixtures.buildFromSource("same-epoch", source).flatMap: ir =>
        Consistency.runConsistencyChecks(ir, VerificationConfig.Default).map: report =>
          val result = report.checks.find(_.kind == CheckKind.Feasibility)
          assertEquals(result.map(_.status), Some(expected), report.checks.toString)
