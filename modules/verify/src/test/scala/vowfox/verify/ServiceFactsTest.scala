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
        assertEquals(
          report.checks.map(_.status),
          List(CheckOutcome.Sat, expected, expected, CheckOutcome.Sat)
        )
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

  List((0, CheckOutcome.Sat), (1, CheckOutcome.Unsat)).foreach: (limit, expected) =>
    test(s"Alloy assumes the fact in both states but checks the post-invariant for limit $limit"):
      val spec = s"""service Members {
             |  entity Reader { }
             |  state { readers: Set[Reader] }
             |  fact limit: some group in ^readers | group = readers and #group <= $limit
             |  invariant noReaders: #readers = 0
             |  operation Change {
             |    requires: #readers = 0
             |    ensures: #readers' >= 0
             |  }
             |}""".stripMargin
      check(spec).map: report =>
        val result =
          report.checks.find(_.kind == CheckKind.Preservation).getOrElse(fail("missing check"))
        assertEquals(result.tool, VerifierTool.Alloy)
        assertEquals(result.status, expected)

  test("an unrelated fact does not displace a conflicting invariant pair from the explanation"):
    val spec = """service Counter {
          |  state { n: Int }
          |  fact unrelated: true
          |  invariant negative: n < 0
          |  invariant positive: n > 0
          |}""".stripMargin
    check(spec).map: report =>
      val diag = report.checks.head.diagnostic.getOrElse(fail("missing diagnostic"))
      assert(diag.suggestion.exists(s =>
        s.contains("negative") && s.contains("positive") && !s.contains("unrelated")
      ))
      assert(diag.narrative.exists(_.contains("unsat core")))

  test("a contradiction between facts does not name nonexistent invariants"):
    val spec = """service Counter {
          |  state { n: Int }
          |  fact negative: n < 0
          |  fact positive: n > 0
          |}""".stripMargin
    check(spec).map: report =>
      val diag = report.checks.head.diagnostic.getOrElse(fail("missing diagnostic"))
      assert(!List(Some(diag.message), diag.suggestion, diag.narrative).flatten.exists(
        _.contains("invariant")
      ))
      assertEquals(diag.coreSpans.size, 2)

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
            |  invariant positive: n > 0
            |  fact valid: n < 10
            |  fact invalid: n' = 1
            |}""".stripMargin
    check(spec).map: report =>
      assert(!report.ok)
      assertEquals(report.checks.head.status, CheckOutcome.Skipped)
      val at = report.checks.head.diagnostic.flatMap(_.primarySpan)
      assertEquals(
        at.collect { case vowfox.ir.generated.VowfoxGenerated.SpanT(line, _, _, _) => line },
        Some(BigInt(5))
      )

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
