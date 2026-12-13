package vowfox.synth

import cats.effect.IO
import cats.syntax.traverse.*
import munit.CatsEffectSuite
import vowfox.synth.DafnyOutputParser.MethodResult

class HintDiscoveryTest extends CatsEffectSuite:
  private val category = "postcondition_violation"
  private val previous = """opaque function Restricted(n: int): int { n + 1 }
    |method PrivateOperation(n: int) returns (r: int)
    |  ensures r == n + 1
    |{
    |  r := Restricted(n);
    |}
    |""".stripMargin
  private val repaired = previous.replace("  r :=", "  reveal Restricted();\n  r :=")
  private val scope    = "PrivateOperation (correctness)"
  private val failure =
    MethodResult(scope, "Errors", List(VerifierError(category, "sensitive message")))
  private val proof    = MethodResult(scope, "Correct", Nil)
  private val rejected = VerifierRun(List(failure), "", "", 4, 1L)
  private val accepted = VerifierRun(List(proof), "", "", 0, 1L)

  test("group by diagnostic and edit with stable, private provenance and no automatic promotion"):
    for
      mock <- MockDafnyVerifier.of(List.fill(3)(List(Right(rejected), Right(accepted))).flatten)
      records <- List("Restricted", "Other", "Restricted").traverse: n =>
                   HintDiscovery.replay(
                     previous.replace("Restricted", n),
                     repaired.replace("Restricted", n),
                     mock,
                     5
                   )
    yield
      val candidates = HintDiscovery.group(records.flatMap(_.toOption.flatten))
      assertEquals(candidates.size, 1)
      val c = candidates.headOption.getOrElse(fail("missing candidate"))
      assertEquals(c.pattern, HintDiscovery.Pattern.Reveal)
      assertEquals(c.category, category)
      assertEquals(c.provenance.distinct.size, 2)
      assert(c.provenance.forall(_.matches("[a-f0-9]{64}")))
      val rendered = c.json.noSpaces
      List("PrivateOperation", "Restricted", "Other", "sensitive", "n + 1").foreach(s =>
        assert(!rendered.contains(s))
      )
      assert(rendered.contains("needs_review"))
      assert(!HintLibrary.forCategory(category, Int.MaxValue).exists(
        _.description == c.pattern.suggestion
      ))

  test("reject unsafe statements, edits to logic and changed contracts before starting Dafny"):
    val variants = List(
      "assume false;",
      "expect false;",
      "r := 2;",
      "assert {:axiom} true;",
      "assert x == x; assume false;",
      "requires false"
    )
    for
      mock <- MockDafnyVerifier.of(Nil)
      results <- variants.traverse: replacement =>
                   HintDiscovery.replay(
                     previous,
                     repaired.replace("reveal Restricted();", replacement),
                     mock,
                     5
                   )
      changed <- HintDiscovery.replay(
                   previous,
                   repaired.replace("ensures r == n + 1", "ensures true"),
                   mock,
                   5
                 )
      calls <- mock.calls
    yield
      assertEquals(changed, Right(None))
      assert(results.forall(_.exists(_.isEmpty)))
      assert(calls.isEmpty)

  test("inline comments and negated membership do not hide a proof edit"):
    for
      mock <- MockDafnyVerifier.of(List(Right(rejected), Right(accepted)))
      result <- HintDiscovery.replay(
                  previous,
                  repaired.replace("reveal Restricted();", "assert k !in keys; // assume nothing"),
                  mock,
                  5
                )
    yield assertEquals(
      result.toOption.flatten.map(_.pattern),
      Some(HintDiscovery.Pattern.Membership)
    )

  test("the previous failure and every repaired scope must be confirmed"):
    val helper    = failure.copy(name = "Helper (correctness)")
    val changed   = accepted.copy(methods = List(proof.copy(name = "Different (correctness)")))
    val ambiguous = rejected.copy(methods = List(failure, helper))
    val cases = List(
      List(accepted),
      List(ambiguous),
      List(rejected, changed),
      List(rejected, rejected),
      List(rejected, accepted.copy(methods = List(proof, helper)))
    )
    cases.traverse: plan =>
      MockDafnyVerifier.of(plan.map(Right(_))).flatMap: mock =>
        HintDiscovery.replay(previous, repaired, mock, 5).map(result =>
          assert(result.exists(_.isEmpty))
        )
    .void

  test("a real Dafny run confirms a reveal repair with its original postcondition"):
    DafnyCli.resolveBinary(None).flatMap:
      case Left(reason) => IO(assume(false, reason))
      case Right(binary) => DafnyCli.make(binary).use: verifier =>
          HintDiscovery.replay(previous, repaired, verifier, 15).map: result =>
            assertEquals(result.toOption.flatten.map(_.pattern), Some(HintDiscovery.Pattern.Reveal))

  test("held-out integer and sequence operations independently verify with the proposed reveal"):
    val tasks = List(
      ("ComputeFee", "int", "n * n + 4"),
      ("CountLoans", "seq<int>", "|n|")
    )
    DafnyCli.resolveBinary(None).flatMap:
      case Left(reason) => IO(assume(false, reason))
      case Right(binary) => DafnyCli.make(binary).use: verifier =>
          tasks.traverse: (operation, tpe, expression) =>
            val before = previous.replace("PrivateOperation", operation).replace(
              "n: int",
              s"n: $tpe"
            ).replace("n + 1", expression)
            val after = before.replace("  r :=", "  reveal Restricted();\n  r :=")
            HintDiscovery.replay(before, after, verifier, 15).map: evidence =>
              assertEquals(
                evidence.toOption.flatten.map(_.pattern),
                Some(HintDiscovery.Pattern.Reveal)
              )
          .void
