package vowfox.verify.z3

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.parser.testutil.SpecFixtures
import vowfox.verify.CheckOutcome
import vowfox.verify.CheckStatus

class PreservationPlanTest extends CatsEffectSuite:
  List(
    (CheckStatus.Sat, CheckOutcome.Sat, CheckOutcome.Unsat),
    (CheckStatus.Unsat, CheckOutcome.Unsat, CheckOutcome.Sat),
    (CheckStatus.Unknown, CheckOutcome.Unknown, CheckOutcome.Unknown)
  ).foreach: (raw, witness, counterexample) =>
    test(s"normalize $raw for both solver polarities"):
      IO:
        assertEquals(CheckOutcome.fromStatus(raw), witness)
        assertEquals(CheckOutcome.interpret(raw, counterexample = true), counterexample)

  test(
    "compiled preservation plan isolates state from shadowing, frames and negates just one goal"
  ):
    val source =
      """service Desk {
        |  state { readers: Int pending: Int }
        |  fact capacity: readers <= 5
        |  invariant safe: readers >= 0
        |  invariant queue: pending >= 0
        |  operation Admit {
        |    input: readers: Int
        |    requires: readers > 0
        |    ensures: pending' = pending + readers
        |  }
        |}""".stripMargin
    SpecFixtures.buildFromSource("preservation-plan", source).flatMap: ir =>
      val op   = svcOperations(ir).headOption.getOrElse(fail("operation missing"))
      val goal = svcInvariants(ir).headOption.getOrElse(fail("invariant missing"))
      Translator.translateOperationPreservation(ir, op, goal).map: result =>
        val script = result.fold(e => fail(e.message), identity)
        assertEquals(
          script.assertions.map(SmtLib.renderExpr),
          List(
            "(<= state_readers 5)",
            "(<= state_readers_post 5)",
            "(>= state_readers 0)",
            "(>= state_pending 0)",
            "(< 0 input_Admit_readers)",
            "(= state_pending_post (+ state_pending input_Admit_readers))",
            "(= state_readers_post state_readers)",
            "(not (>= state_readers_post 0))"
          )
        )
