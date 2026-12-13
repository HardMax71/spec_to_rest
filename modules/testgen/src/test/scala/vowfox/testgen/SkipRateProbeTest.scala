package vowfox.testgen

import munit.CatsEffectSuite
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.parser.testutil.SpecFixtures

class SkipRateProbeTest extends CatsEffectSuite:

  private def measure(name: String) =
    SpecFixtures.loadIR(name).map: ir =>
      var total       = 0
      var skipped     = 0
      val skipReasons = scala.collection.mutable.ListBuffer.empty[String]
      svcOperations(ir).foreach: op =>
        val reqCtx = TestCtx.fromOperation(op, ir, CaptureMode.PreState)
        val ensCtx = TestCtx.fromOperation(op, ir, CaptureMode.PostState)
        operRequires(op).foreach: e =>
          total += 1
          ExprToPython.translate(e, reqCtx) match
            case Translated.Skip(r, _) =>
              skipped += 1; skipReasons += s"${operName(op)}.requires: $r"
            case _ => ()
        operEnsures(op).foreach: e =>
          total += 1
          ExprToPython.translate(e, ensCtx) match
            case Translated.Skip(r, _) =>
              skipped += 1; skipReasons += s"${operName(op)}.ensures: $r"
            case _ => ()
      svcInvariants(ir).foreach: inv =>
        total += 1
        ExprToPython.translate(invBody(inv), baseCtx(ir)) match
          case Translated.Skip(r, _) =>
            skipped += 1
            skipReasons += s"invariant ${invName(inv).getOrElse("<anon>")}: $r"
          case _ => ()
      val rate = if total == 0 then 0.0 else skipped.toDouble / total.toDouble
      println(f"[fixtures/spec/$name.spec] total=$total skipped=$skipped rate=${rate * 100}%.1f%%")
      skipReasons.foreach(r => println(s"  - $r"))
      (total, skipped, rate)

  private def baseCtx(ir: ServiceIRFull) =
    val stateFields = irStateFields(ir)
    val stateNames  = stateFields.map(stfName).toSet
    val enumVals    = svcEnums(ir).map(e => enmName(e) -> enmVariants(e).toSet).toMap
    val mapNames = stateFields.collect {
      case f if stfType(f) match { case _: MapTypeF => true; case _ => false } => stfName(f)
    }.toSet
    TestCtx(
      inputs = Set.empty,
      outputs = Set.empty,
      stateFields = stateNames,
      mapStateFields = mapNames,
      enumValues = enumVals,
      userFunctions = svcFunctions(ir).map(f => fncName(f) -> f).toMap,
      userPredicates = svcPredicates(ir).map(p => prdName(p) -> p).toMap,
      boundVars = Set.empty,
      capture = CaptureMode.PostState
    )

  List(
    ("safe_counter", 5, 0, "count is an Int scalar backed by service_state since #407"),
    (
      "url_shortener",
      21,
      1,
      "base_url is unbacked scalar state (String, outside the #407 Int scope)"
    ),
    (
      "todo_list",
      52,
      2,
      "next_id is scalar-backed now (its freshness universal is vacuous at the empty seed) but only kernel-routed ops maintain it; this probe emits without a kernel, so the two counter ensures still skip here and check under --with-synthesis"
    ),
    (
      "ecommerce",
      86,
      9,
      "86 clauses (was 84): ListOrders gains a completeness ensures and the state gains the orderKeyMatchesId invariant, both in-subset, so the total rises by two with the skip set held. next_order_id, next_payment_id and next_line_item_id are scalar-backed, but the nine counter ensures only check when the ops route through the kernel; without one, as in this probe, they skip as before"
    ),
    (
      "edge_cases",
      29,
      3,
      "29/3 (was 29/0): NoOutput and PrimedVars update plain but take inputs, so the direct scalar path (#407, input-free ops only) never implemented them; their plain ensures were latent-untrue and now honestly skip unless kernel-routed"
    ),
    (
      "auth_service",
      47,
      5,
      "47 clauses (was 44): Register gains the display_name cap and email length requires and the state gains nextSessionIdPositive, realizability bounds for the synthesized kernels. The counters and login_attempts are backed now, but the five ensures over them check only when kernel-routed; this kernel-less probe still skips them"
    )
  ).foreach: (name, expectedTotal, expectedSkipped, why) =>
    test(s"$name: $expectedTotal clauses, $expectedSkipped skips ($why)"):
      measure(name).map: (total, skipped, _) =>
        assertEquals(total, expectedTotal)
        assertEquals(skipped, expectedSkipped)
