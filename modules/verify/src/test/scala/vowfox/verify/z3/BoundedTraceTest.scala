package vowfox.verify.z3

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.ir.VerifyError
import vowfox.parser.testutil.SpecFixtures

class BoundedTraceTest extends CatsEffectSuite:
  private val counter =
    """service Counter {
      |  state { n: Int frozen: Bool }
      |  predicate initial() = n = 0 and not frozen
      |  predicate never() = n < 0 or frozen
      |  predicate goal() = n = 2
      |  predicate impossible() = n = 3
      |  fact limit: n <= 2
      |  operation Next {
      |    input: inc: Int
      |    output: count: Int
      |    requires: inc = 1
      |    ensures: n' = n + inc count = n'
      |  }
      |  temporal progress: eventually(n = 3)
      |  temporal safe: always(n < 2)
      |}""".stripMargin

  private val progress = TraceQuery.Temporal("progress")
  private def check(
      source: String,
      query: TraceQuery,
      steps: Int,
      fair: List[String] = Nil,
      start: String = "initial"
  ): IO[TraceReport] =
    SpecFixtures.buildFromSource("traces", source).flatMap: ir =>
      BoundedTrace.run(ir, TraceRequest(start, query, steps, fair)).map(_.fold(
        e => fail(e.toString),
        identity
      ))

  List(
    (TraceQuery.Reach("goal"), 1, "no-match-within-bound", false),
    (TraceQuery.Reach("never"), 3, "no-match-within-bound", false),
    (TraceQuery.Reach("initial"), 0, "witness", true),
    (TraceQuery.Deadlock, 1, "no-match-within-bound", true),
    (TraceQuery.Deadlock, 2, "counterexample", false),
    (TraceQuery.Temporal("safe"), 2, "counterexample", false),
    (progress, 1, "no-match-within-bound", true),
    (progress, 2, "counterexample", false)
  ).foreach: (query, bound, expected, ok) =>
    test(s"$query through $bound actions yields $expected"):
      check(counter, query, bound).map: report =>
        assertEquals(report.outcome, expected)
        assertEquals(report.satisfied, ok)
        if expected == "counterexample" then
          val path = report.path.getOrElse(fail("missing counterexample"))
          assertEquals(path.actions.length, 2)
          assertEquals(path.states.map(_("frozen")), List.fill(3)("false"))

  test("shortest witness retains input and output values from each step"):
    check(counter, TraceQuery.Reach("goal"), 4).map: report =>
      val path = report.path.getOrElse(fail("missing witness"))
      assertEquals(path.states.map(_("n")), List("0", "1", "2"))
      assertEquals(path.actions.map(_.inputs("inc")), List("1", "1"))
      assertEquals(path.actions.map(_.outputs("count")), List("1", "2"))

  test("negative trace values use decimal notation"):
    val source = counter.replace("n = 0 and", "n = 0 - 1 and")
    check(source, TraceQuery.Reach("initial"), 0).map: report =>
      assertEquals(report.path.toList.flatMap(_.states).map(_("n")), List("-1"))

  test("empty initial set cannot yield a vacuous safety pass"):
    check(counter, TraceQuery.Temporal("safe"), 3, start = "impossible").map: r =>
      assertEquals(r.outcome, "no-initial-state")
      assert(!r.satisfied)

  private def desk = IO.blocking(
    java.nio.file.Files.readString(java.nio.file.Path.of("docs/public/examples/library-trace.spec"))
  )

  test("an existential witness coexists with an unfair infinite execution"):
    for
      source  <- desk
      reached <- check(source, TraceQuery.Reach("served"), 2)
      loop    <- check(source, progress, 2)
      fair    <- check(source, progress, 2, List("Serve"))
      declared <- check(
                    source.replace(
                      "temporal progress",
                      "temporal schedule: fairness(Serve)\n  temporal progress"
                    ),
                    progress,
                    2
                  )
    yield
      assert(reached.satisfied)
      assertEquals(loop.path.flatMap(_.loopStart), Some(0))
      assertEquals(loop.path.toList.flatMap(_.actions.map(_.operation)), List("Delay"))
      assert(fair.satisfied && declared.satisfied)
      assertEquals(declared.fairness, List("Serve"))

  test("weak fairness permits a cycle when the action is periodically disabled"):
    val source =
      """service Shelf {
        |  state { canServe: Bool served: Bool }
        |  predicate initial() = canServe and not served
        |  operation Toggle { ensures: canServe' = not canServe }
        |  operation Serve { requires: canServe ensures: served' }
        |  temporal progress: eventually(served)
        |}""".stripMargin
    check(source, progress, 2, List("Serve")).map: result =>
      assertEquals(result.path.flatMap(_.loopStart), Some(0))
      assertEquals(result.path.toList.flatMap(_.actions.map(_.operation)), List("Toggle", "Toggle"))

  test("unsupported collections give a translation limit"):
    val source = "service Shelf { state { books: Set[Int] } predicate initial() = true }"
    SpecFixtures.buildFromSource("collections", source).flatMap: ir =>
      BoundedTrace.run(ir, TraceRequest("initial", TraceQuery.Deadlock, 1)).map: result =>
        assert(result.left.exists {
          case _: VerifyError.Translator => true
          case _                         => false
        })
