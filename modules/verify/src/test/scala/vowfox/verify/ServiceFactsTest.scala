package vowfox.verify

import munit.CatsEffectSuite
import vowfox.verify.testutil.SpecFixtures

class ServiceFactsTest extends CatsEffectSuite:

  private def check(source: String) =
    SpecFixtures.buildFromSource("service-facts", source).flatMap: ir =>
      Consistency.runConsistencyChecks(ir, VerificationConfig.Default.copy(captureCore = true))

  test("explain identifies the fact that conflicts with an invariant"):
    val spec = """service FactDemo {
            |  state { n: Int }
            |  fact mustBeNegative: n < 0
            |  invariant nonnegative: n >= 0
            |}""".stripMargin
    check(spec).map: report =>
      assertEquals(report.outcome, VerificationOutcome.Violation)
      val global = report.checks.head
      assertEquals(global.sourceSpans.size, 2)
      val diag = global.diagnostic.getOrElse(fail("missing diagnostic"))
      assertEquals(diag.category, DiagnosticCategory.ContradictoryInvariants)
      assert(diag.relatedSpans.exists(_.note.contains("mustBeNegative")))
      assert(diag.coreSpans.exists(_.note.contains("mustBeNegative")), diag.toString)
      assert(!diag.suggestion.exists(_.contains("on its own")))

  List(
    ("n < 0", CheckOutcome.Unsat),
    ("n = 0", CheckOutcome.Sat)
  ).foreach: (precondition, expected) =>
    test(s"requires and enabled both respect an inlined fact under $precondition"):
      val spec = s"""service Counter {
               |  state { n: Int }
               |  predicate allowed(v: Int) = v >= 0
               |  fact bound: allowed(n)
               |  operation Read {
               |    requires: $precondition
               |    ensures: n' = n
               |  }
               |}""".stripMargin
      check(spec).map: report =>
        assertEquals(report.checks.map(_.status), List(CheckOutcome.Sat, expected, expected))
        assert(report.checks.forall(_.trust == TrustLevel.Sound))

  List(("n >= 0", CheckOutcome.Sat), ("n >= -1", CheckOutcome.Unsat)).foreach: (fact, expected) =>
    test(s"preservation assumes $fact after the call without assuming the target invariant"):
      val spec = s"""service Counter {
               |  state { n: Int }
               |  fact bound: $fact
               |  invariant nonnegative: n >= 0
               |  operation Change {
               |    input: delta: Int
               |    requires: delta >= -1
               |    ensures: n' = delta
               |  }
               |}""".stripMargin
      check(spec).map: report =>
        val result =
          report.checks.find(_.kind == CheckKind.Preservation).getOrElse(fail("missing check"))
        assertEquals(result.status, expected)

  test("a powerset fact selects Alloy and restricts enabled and temporal witnesses"):
    val spec = """service Members {
            |  entity Reader { }
            |  state { readers: Set[Reader] }
            |  fact empty: some group in ^readers | group = readers and #group = 0
            |  invariant nonnegative: #readers >= 0
            |  operation Register {
            |    requires: #readers > 0
            |    ensures: readers' = readers
            |  }
            |  temporal notEmpty: eventually(some r in readers | r = r)
            |}""".stripMargin
    check(spec).map: report =>
      assert(report.checks.forall(_.tool == VerifierTool.Alloy))
      val statuses = report.checks.map(c => c.id -> c.status).toMap
      assertEquals(statuses("global"), CheckOutcome.Sat)
      assertEquals(statuses("Register.requires"), CheckOutcome.Unsat)
      assertEquals(statuses("Register.enabled"), CheckOutcome.Unsat)
      assertEquals(statuses("temporal.notEmpty"), CheckOutcome.Unsat)

  test("Alloy assumes facts in both states but only checks the invariant after the call"):
    val spec = """service Members {
            |  entity Reader { }
            |  state { readers: Set[Reader] }
            |  fact empty: some group in ^readers | group = readers and #group = 0
            |  invariant noReaders: #readers = 0
            |  operation Change {
            |    requires: #readers = 0
            |    ensures: #readers' >= 0
            |  }
            |}""".stripMargin
    check(spec).map: report =>
      assert(report.ok, report.checks.map(c => c.id -> c.detail).toString)

  test("a Boolean literal in a service fact is declared in an Alloy temporal query"):
    val spec = """service Members {
            |  entity Reader { }
            |  state { readers: Set[Reader] }
            |  fact closed: false
            |  temporal notEmpty: eventually(some r in readers | r = r)
            |}""".stripMargin
    check(spec).map: report =>
      assertEquals(report.checks.map(_.status), List(CheckOutcome.Unsat, CheckOutcome.Unsat))

  test("an unsupported fact makes the dependent checks incomplete"):
    val spec = """service Shelf {
            |  entity Book { tag: String }
            |  state { books: Seq[Book] }
            |  fact rare: #{ b in books | b.tag = "rare" } < 5
            |  operation Keep {
            |    requires: true
            |    ensures: books' = books
            |  }
            |}""".stripMargin
    check(spec).map: report =>
      assert(!report.complete)
      assert(report.checks.forall(c =>
        c.trust == TrustLevel.BestEffort && c.status == CheckOutcome.Skipped
      ))
      assert(report.checks.forall(_.diagnostic.exists(_.message.contains("rare"))))

  test("a fact cannot refer to a post-state"):
    val spec = """service One {
            |  state { n: Int }
            |  fact invalid: n' = 1
            |}""".stripMargin
    check(spec).map: report =>
      assert(!report.ok)
      assertEquals(report.checks.head.status, CheckOutcome.Skipped)

  test("a fact cannot capture an operation parameter"):
    val spec = """service Counter {
            |  state { n: Int }
            |  fact invalid: amount = amount
            |  operation Read {
            |    input: amount: Int
            |    requires: amount >= 0
            |  }
            |}""".stripMargin
    check(spec).map: report =>
      assert(!report.ok)
      assert(report.checks.forall(_.diagnostic.exists(_.message.contains("amount"))))
