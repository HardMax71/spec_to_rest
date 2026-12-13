package vowfox.verify

import munit.CatsEffectSuite
import vowfox.ir.TransitionContracts
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.verify.testutil.SpecFixtures

class TransitionContractsTest extends CatsEffectSuite:

  private def spec(edges: String, requires: String = "id in orders") =
    s"""service Orders {
       |  enum Status { OPEN, HELD, PAID }
       |  entity Order { id: Int status: Status amount: Int }
       |  state { orders: Int -> lone Order }
       |  transition Lifecycle {
       |    entity: Order
       |    field: status
       |    $edges
       |  }
       |  operation Pay {
       |    input: id: Int, amount: Int
       |    requires: $requires
       |    ensures: orders'[id].status = PAID
       |  }
       |}""".stripMargin

  private val payment = "OPEN -> PAID via Pay when amount = self.amount"

  List(
    ("a false guard", "OPEN -> PAID via Pay when false", "true", false),
    ("input shadows the field", payment, "amount != orders[id].amount", false),
    ("wrong source", payment, "orders[id].status = HELD", false),
    ("matching edge", payment, "orders[id].status = OPEN", true),
    ("second source", payment + "\n HELD -> PAID via Pay", "orders[id].status = HELD", true)
  ).foreach: (name, rules, extra, enabled) =>
    test(s"transition enabling checks $name"):
      for
        ir     <- SpecFixtures.buildFromSource("orders", spec(rules, s"id in orders and $extra"))
        report <- Consistency.runConsistencyChecks(ir, VerificationConfig.Default)
      yield
        val check = report.checks.find(_.kind == CheckKind.Enabled).getOrElse(fail(report.toString))
        assertEquals(check.status, if enabled then CheckOutcome.Sat else CheckOutcome.Unsat)

  test("a missing row binding is diagnosed even without invariants"):
    SpecFixtures.buildFromSource("orders", spec(payment, "true")).map: ir =>
      assert(TransitionContracts.lower(ir).left.exists(_.message.contains("membership")))

  test("direct verification fails on an invalid transition binding"):
    for
      ir     <- SpecFixtures.buildFromSource("orders", spec(payment, "true"))
      result <- Consistency.runConsistencyChecks(ir, VerificationConfig.Default).attempt
    yield assert(result.left.exists(_.getMessage.contains("membership")))

  test("separate declarations for the same field are alternative edges"):
    val edges = payment + "\n } transition Other { entity: Order field: status HELD -> PAID via Pay"
    for
      ir <- SpecFixtures.buildFromSource(
              "orders",
              spec(edges, "id in orders and orders[id].status = HELD")
            )
      report <- Consistency.runConsistencyChecks(ir, VerificationConfig.Default)
    yield assert(report.ok, report.toString)

  test("diagnostics identify the declaration containing the invalid edge"):
    val edges =
      payment + "\n } transition Other { entity: Order field: status HELD -> UNKNOWN via Pay"
    SpecFixtures.buildFromSource("orders", spec(edges)).map: ir =>
      assert(
        TransitionContracts.lower(ir).left.exists(_.message.contains("Transition Other via Pay"))
      )

  test("multiple destinations stay paired with the right source and guard"):
    val edges = payment + "\n HELD -> OPEN via Pay when amount > 0"
    SpecFixtures.buildFromSource("orders", spec(edges)).map: ir =>
      val lowered = TransitionContracts.lower(ir).toOption.getOrElse(fail("lowering failed"))
      val op      = svcOperations(lowered).head
      operEnsures(op).last match
        case BinaryOpF(BOr(), BinaryOpF(BAnd(), _, left, _), BinaryOpF(BAnd(), _, right, _), _) =>
          assert(free_vars(left).contains("PAID"))
          assert(free_vars(right).contains("OPEN"))
        case other => fail(s"unpaired destinations: $other")
      val twice = TransitionContracts.lower(lowered).toOption.getOrElse(fail("lowering failed"))
      assertEquals(svcOperations(twice).map(operEnsures), svcOperations(lowered).map(operEnsures))

  List("todo_list", "ecommerce").foreach: name =>
    test(s"$name transition obligations preserve frames, including optional comparisons"):
      for
        ir     <- SpecFixtures.loadIR(name)
        report <- Consistency.runConsistencyChecks(ir, VerificationConfig.Default)
      yield assert(report.ok, report.checks.filterNot(_.status == CheckOutcome.Sat).toString)
