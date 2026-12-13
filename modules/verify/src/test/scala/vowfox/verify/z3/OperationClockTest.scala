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
