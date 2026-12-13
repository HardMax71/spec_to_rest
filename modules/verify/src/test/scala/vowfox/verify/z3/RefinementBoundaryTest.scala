package vowfox.verify.z3

import munit.CatsEffectSuite
import vowfox.parser.testutil.SpecFixtures
import vowfox.verify.CheckOutcome
import vowfox.verify.Consistency
import vowfox.verify.VerificationConfig

class RefinementBoundaryTest extends CatsEffectSuite:
  List(0, 1, 30, 31).foreach: days =>
    test(s"Days enforces both bounds for input, output and optional values at $days"):
      val source =
        s"""service Library {
           |  type Positive = Int where value > 0
           |  type Days = Positive where value <= 30
           |  operation Extend {
           |    input: days: Days
           |    requires: days = $days
           |  }
           |  operation Return { output: result: Days ensures: result = $days }
           |  operation Delay {
           |    input: extension: Option[Days]
           |    requires: extension != none and extension + 0 = $days
           |  }
           |  operation Omit {
           |    input: extension: Option[Days]
           |    requires: extension = none
           |  }
           |}""".stripMargin
      for
        ir     <- SpecFixtures.buildFromSource("day-bounds", source)
        report <- Consistency.runConsistencyChecks(ir, VerificationConfig.Default)
      yield
        val expected = if days >= 1 && days <= 30 then CheckOutcome.Sat else CheckOutcome.Unsat
        val checks   = report.checks.map(c => c.id -> c.status).toMap
        List("Extend.requires", "Return.realizable", "Delay.requires").foreach: id =>
          assertEquals(checks.get(id), Some(expected), report.toString)
        assertEquals(checks.get("Omit.requires"), Some(CheckOutcome.Sat))
