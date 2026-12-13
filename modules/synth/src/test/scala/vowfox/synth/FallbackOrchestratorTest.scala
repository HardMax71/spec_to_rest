package vowfox.synth

import cats.effect.IO
import cats.effect.kernel.Resource
import munit.CatsEffectSuite
import vowfox.ir.generated.VowfoxGenerated.classificationOperationName
import vowfox.synth.providers.RoutingProvider

import java.nio.file.Files
import java.nio.file.Path

class FallbackOrchestratorTest extends CatsEffectSuite:

  private val validBody =
    """```dafny
      |method Increment(st: ServiceState)
      |  requires ServiceStateInv(st)
      |  ensures st.count == old(st.count) + 1
      |  ensures ServiceStateInv(st)
      |  modifies st
      |{
      |  st.count := st.count + 1;
      |}
      |```""".stripMargin

  private val brokenBody =
    """```dafny
      |method Increment(st: ServiceState)
      |  requires ServiceStateInv(st)
      |  ensures st.count == old(st.count) + 1
      |  ensures ServiceStateInv(st)
      |  modifies st
      |{
      |  st.count := st.count;
      |}
      |```""".stripMargin

  private def llmResp(text: String, in: Int = 100, out: Int = 200, model: String): LlmResponse =
    LlmResponse(text, TokenUsage(in, out), model)

  private val postcondError =
    VerifierError("postcondition_violation", "ensures clause not established", Some(7), Some(0))

  private def correctRun(name: String): VerifierRun =
    MockDafnyVerifier.run(List(MockDafnyVerifier.correct(name)))

  private def failingRun(name: String): VerifierRun =
    MockDafnyVerifier.run(List(MockDafnyVerifier.errors(name, List(postcondError))))

  private def tempDir(prefix: String): Resource[IO, Path] =
    Resource.make(IO.blocking(Files.createTempDirectory(prefix))): dir =>
      IO.blocking {
        import scala.jdk.StreamConverters.*
        scala.util.Using.resource(Files.walk(dir)): stream =>
          stream.toScala(List).reverse.foreach: p =>
            val _ = Files.deleteIfExists(p)
      }

  private val perAttempt = CegisBudget.Default.copy(maxIterations = 2, maxCostUsd = 100.0)

  test("verifies on first attempt → no escalation, single attempt record"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.of(List(Right(llmResp(validBody, model = "claude-sonnet-4-6"))))
          verifier <-
            MockDafnyVerifier.of(List(Right(correctRun(classificationOperationName(c)))))
          tracker <- Tracker.empty
          orch = new FallbackOrchestrator(
                   provider,
                   verifier,
                   None,
                   None,
                   tracker,
                   perAttempt,
                   FallbackBudget.Default.copy(modelLadder = List("claude-sonnet-4-6"))
                 )
          out <- orch.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
        yield out match
          case v: FallbackOutcome.Verified =>
            assertEquals(v.attempts.length, 1)
            assertEquals(v.finalStrategy, PromptStrategy.ZeroShot)
            assertEquals(v.finalModel, "claude-sonnet-4-6")
            assert(v.body.contains("st.count := st.count + 1"))
          case other => fail(s"expected Verified, got $other")

  test("strategy switch: ZeroShot fails, ChainOfThought verifies"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          // Two LLM calls per attempt at most (perAttempt.maxIterations=2).
          // Attempt 1 (ZeroShot): broken → failingRun → broken → failingRun (aborts on repeated error or budget).
          // Attempt 2 (ChainOfThought): valid → correctRun.
          provider <- MockProvider.of(
                        List(
                          Right(llmResp(brokenBody, model = "claude-sonnet-4-6")),
                          Right(llmResp(brokenBody, model = "claude-sonnet-4-6")),
                          Right(llmResp(validBody, model = "claude-sonnet-4-6"))
                        )
                      )
          verifier <- MockDafnyVerifier.of(
                        List(
                          Right(failingRun(classificationOperationName(c))),
                          Right(failingRun(classificationOperationName(c))),
                          Right(correctRun(classificationOperationName(c)))
                        )
                      )
          tracker <- Tracker.empty
          orch = new FallbackOrchestrator(
                   provider,
                   verifier,
                   None,
                   None,
                   tracker,
                   perAttempt,
                   FallbackBudget.Default.copy(
                     promptStrategies = List(
                       PromptStrategy.ZeroShot,
                       PromptStrategy.ChainOfThought
                     ),
                     modelLadder = List("claude-sonnet-4-6")
                   )
                 )
          out <- orch.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
        yield out match
          case v: FallbackOutcome.Verified =>
            assertEquals(v.finalStrategy, PromptStrategy.ChainOfThought)
            assertEquals(v.attempts.length, 2)
          case other => fail(s"expected Verified after escalation, got $other")

  test("model escalation: m1 fails on both strategies, m2 verifies"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.of(
                        List(
                          // m1 ZeroShot: 1 broken iter → abort (budget=1)
                          Right(llmResp(brokenBody, model = "claude-sonnet-4-6")),
                          // m1 ChainOfThought: 1 broken
                          Right(llmResp(brokenBody, model = "claude-sonnet-4-6")),
                          // m2 ZeroShot: valid
                          Right(llmResp(validBody, model = "claude-opus-4-6"))
                        )
                      )
          verifier <- MockDafnyVerifier.of(
                        List(
                          Right(failingRun(classificationOperationName(c))),
                          Right(failingRun(classificationOperationName(c))),
                          Right(correctRun(classificationOperationName(c)))
                        )
                      )
          tracker <- Tracker.empty
          orch = new FallbackOrchestrator(
                   provider,
                   verifier,
                   None,
                   None,
                   tracker,
                   perAttempt.copy(maxIterations = 1),
                   FallbackBudget.Default.copy(
                     promptStrategies = List(
                       PromptStrategy.ZeroShot,
                       PromptStrategy.ChainOfThought
                     ),
                     modelLadder = List("claude-sonnet-4-6", "claude-opus-4-6")
                   )
                 )
          out <- orch.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
        yield out match
          case v: FallbackOutcome.Verified =>
            assertEquals(v.finalModel, "claude-opus-4-6")
            assertEquals(v.finalStrategy, PromptStrategy.ZeroShot)
            assertEquals(v.attempts.length, 3)
          case other => fail(s"expected Verified after model escalation, got $other")

  test("all attempts abort → SkeletonOnly with provenance and persisted to skeletonCache"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        tempDir("orch-skel").use: dir =>
          for
            provider <- MockProvider.of(
                          List(
                            Right(llmResp(brokenBody, model = "claude-sonnet-4-6")),
                            Right(llmResp(brokenBody, model = "claude-sonnet-4-6"))
                          )
                        )
            verifier <- MockDafnyVerifier.of(
                          List(
                            Right(failingRun(classificationOperationName(c))),
                            Right(failingRun(classificationOperationName(c)))
                          )
                        )
            tracker   <- Tracker.empty
            skelCache <- Cache.make(Cache.skeletonsRoot(dir))
            orch = new FallbackOrchestrator(
                     provider,
                     verifier,
                     None,
                     Some(skelCache),
                     tracker,
                     perAttempt.copy(maxIterations = 1),
                     FallbackBudget.Default.copy(
                       promptStrategies = List(
                         PromptStrategy.ZeroShot,
                         PromptStrategy.ChainOfThought
                       ),
                       modelLadder = List("claude-sonnet-4-6")
                     )
                   )
            req        = SynthRequest(c, h, skel, "claude-sonnet-4-6", temperature = 1.0)
            out       <- orch.run(req)
            persisted <- skelCache.lookup(Cache.keyFor(h, "claude-sonnet-4-6", 1.0))
          yield
            out match
              case s: FallbackOutcome.SkeletonOnly =>
                assertEquals(s.attempts.length, 2)
                assert(s.body.contains("expect false"), s"body: ${s.body}")
                assert(s.body.contains("FALLBACK SKELETON"))
              case other => fail(s"expected SkeletonOnly, got $other")
            persisted match
              case Some(entry) =>
                assertEquals(entry.outcome, CacheOutcome.Skeleton)
                assert(entry.body.contains("expect false"))
              case None => fail("skeleton entry not persisted")

  test("shared cost cap stops escalation mid-plan"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          // = 1000*3/1e6 + 2000*15/1e6 = 0.003 + 0.030 = 0.033 per call
          provider <- MockProvider.of(
                        List(
                          Right(llmResp(
                            brokenBody,
                            in = 1000,
                            out = 2000,
                            model = "claude-sonnet-4-6"
                          )),
                          Right(llmResp(
                            brokenBody,
                            in = 1000,
                            out = 2000,
                            model = "claude-sonnet-4-6"
                          )),
                          Right(llmResp(
                            brokenBody,
                            in = 1000,
                            out = 2000,
                            model = "claude-sonnet-4-6"
                          ))
                        )
                      )
          verifier <- MockDafnyVerifier.of(
                        List(
                          Right(failingRun(classificationOperationName(c))),
                          Right(failingRun(classificationOperationName(c))),
                          Right(failingRun(classificationOperationName(c)))
                        )
                      )
          tracker <- Tracker.empty
          orch = new FallbackOrchestrator(
                   provider,
                   verifier,
                   None,
                   None,
                   tracker,
                   perAttempt.copy(maxIterations = 1),
                   FallbackBudget.Default.copy(
                     // Only the first call fits. A second would cost at least $0.03072 in reserved output.
                     sharedCostCapUsd = 0.05,
                     promptStrategies = List(
                       PromptStrategy.ZeroShot,
                       PromptStrategy.ChainOfThought,
                       PromptStrategy.PlanThenImplement
                     ),
                     modelLadder = List("claude-sonnet-4-6")
                   )
                 )
          out           <- orch.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
          providerCalls <- provider.calls
        yield out match
          case s: FallbackOutcome.SkeletonOnly =>
            assertEquals(providerCalls.length, 1)
            assertEquals(s.attempts.map(_.costUsd).sum, 0.033)
            assert(s.reason.contains("Cost"), s.reason)
          case other => fail(s"expected SkeletonOnly after budget cap, got $other")

  test("when no modelLadder provided, falls back to req.model"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.of(List(Right(llmResp(validBody, model = "gpt-4o-mini"))))
          verifier <-
            MockDafnyVerifier.of(List(Right(correctRun(classificationOperationName(c)))))
          tracker <- Tracker.empty
          orch = new FallbackOrchestrator(
                   provider,
                   verifier,
                   None,
                   None,
                   tracker,
                   perAttempt,
                   FallbackBudget.Default.copy(
                     modelLadder = Nil,
                     promptStrategies = List(PromptStrategy.ZeroShot)
                   )
                 )
          out <- orch.run(SynthRequest(c, h, skel, "gpt-4o-mini"))
        yield out match
          case v: FallbackOutcome.Verified =>
            assertEquals(v.finalModel, "gpt-4o-mini")
          case other => fail(s"expected Verified, got $other")

  test(
    "cross-family escalation: claude attempt aborts, gpt escalation verifies via its own client"
  ):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          anthropic <-
            MockProvider.of(List(Right(llmResp(brokenBody, model = "claude-sonnet-4-6"))))
          openai <- MockProvider.of(List(Right(llmResp(validBody, model = "gpt-5"))))
          router = new RoutingProvider(
                     Map(
                       ModelFamily.Anthropic -> anthropic,
                       ModelFamily.OpenAI    -> openai
                     )
                   )
          verifier <- MockDafnyVerifier.of(
                        List(
                          Right(failingRun(classificationOperationName(c))),
                          Right(correctRun(classificationOperationName(c)))
                        )
                      )
          tracker <- Tracker.empty
          orch = new FallbackOrchestrator(
                   router,
                   verifier,
                   None,
                   None,
                   tracker,
                   perAttempt.copy(maxIterations = 1),
                   FallbackBudget.Default.copy(
                     promptStrategies = List(PromptStrategy.ZeroShot),
                     modelLadder = List("claude-sonnet-4-6", "gpt-5")
                   )
                 )
          out          <- orch.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
          anthropicHit <- anthropic.calls
          openaiHit    <- openai.calls
        yield
          out match
            case v: FallbackOutcome.Verified =>
              assertEquals(v.finalModel, "gpt-5")
              assertEquals(v.attempts.length, 2)
            case other => fail(s"expected cross-family Verified, got $other")
          assertEquals(anthropicHit.map(_.model), List("claude-sonnet-4-6"))
          assertEquals(openaiHit.map(_.model), List("gpt-5"))

  test("a provider failure retains its reservation across model switches and operations"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap: (c, h, skel) =>
      val req    = SynthRequest(c, h, skel, "claude-sonnet-4-6")
      val prompt = PromptBuilder.initial(c, h, skel, PromptStrategy.ZeroShot)
      val estimate = Pricing.estimate(LlmRequest(
        prompt.system,
        prompt.user,
        req.model,
        req.maxTokens,
        req.temperature
      )).getOrElse(fail("missing price"))
      val shared = FallbackBudget(
        promptStrategies = List(PromptStrategy.ZeroShot),
        modelLadder = List(req.model, "claude-opus-4-6"),
        sharedCostCapUsd = estimate.costUsd
      )
      for
        provider <- MockProvider.failing("connection lost after sending the request")
        verifier <- MockDafnyVerifier.of(Nil)
        tracker  <- Tracker.empty
        orch      = new FallbackOrchestrator(provider, verifier, None, None, tracker, perAttempt, shared)
        _        <- orch.run(req)
        _        <- orch.run(req)
        _        <- provider.calls.map(_.map(_.model)).assertEquals(List(req.model))
        summary  <- tracker.summary
      yield
        assertEquals(summary.unconfirmedUsd, estimate.costUsd)
        assertEquals(summary.inputTokens, 0L)
        assertEquals(summary.outputTokens, 0L)

  test("a more expensive model must fit the remaining budget before escalation"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap: (c, h, skel) =>
      val req = SynthRequest(c, h, skel, "gpt-4o-mini")
      val shared = FallbackBudget(
        promptStrategies = List(PromptStrategy.ZeroShot),
        modelLadder = List(req.model, "claude-opus-4-6"),
        sharedCostCapUsd = 0.01
      )
      for
        provider <- MockProvider.of(List(Right(llmResp(brokenBody, model = req.model))))
        verifier <- MockDafnyVerifier.of(List(Right(failingRun(h.name))))
        tracker  <- Tracker.empty
        orch = new FallbackOrchestrator(
                 provider,
                 verifier,
                 None,
                 None,
                 tracker,
                 perAttempt.copy(maxIterations = 1),
                 shared
               )
        result <- orch.run(req)
        _      <- provider.calls.map(_.map(_.model)).assertEquals(List(req.model))
      yield result match
        case s: FallbackOutcome.SkeletonOnly =>
          assertEquals(s.attempts.map(_.model), List(req.model))
          assert(s.reason.contains("Cost"), s.reason)
          assert(s.body.contains("attempts=1"), s.body)
          assert(s.body.contains("model=gpt-4o-mini"), s.body)
        case other => fail(s"expected the upgrade to exceed the budget, got $other")

  test("a rejected plan has zero attempts and names no provider as its final model"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap: (c, h, skel) =>
      val req = SynthRequest(c, h, skel, "gpt-4o-mini")
      for
        provider <- MockProvider.of(Nil)
        verifier <- MockDafnyVerifier.of(Nil)
        tracker  <- Tracker.empty
        orch = new FallbackOrchestrator(
                 provider,
                 verifier,
                 None,
                 None,
                 tracker,
                 perAttempt,
                 FallbackBudget(sharedCostCapUsd = 0.0)
               )
        result <- orch.run(req)
        _      <- provider.calls.map(_.size).assertEquals(0)
      yield result match
        case s: FallbackOutcome.SkeletonOnly =>
          assertEquals(s.attempts, Nil)
          assert(s.reason.contains("Cost"), s.reason)
          assert(s.body.contains("attempts=0 strategy=none model=none"), s.body)
        case other => fail(s"expected zero attempts, got $other")

  test("concurrent operations cannot reserve the same remaining dollar"):
    val amount = RequestEstimate(TokenUsage(100, 100), 1.0)
    for
      tracker <- Tracker.empty
      first    = tracker.reserve("first", "model", amount, Some(CegisBudget.Default))
      second   = tracker.reserve("second", "model", amount, Some(CegisBudget.Default))
      both    <- IO.both(first, second)
      summary <- tracker.summary
    yield
      val reservations = List(both._1, both._2)
      assertEquals(reservations.count(_.isRight), 1)
      assertEquals(
        reservations.flatMap(_.left.toOption),
        List(AbortReason.BudgetExhausted(BudgetKind.Cost))
      )
      assertEquals(summary.unconfirmedUsd, 1.0)
