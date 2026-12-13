package vowfox.synth

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.ir.generated.VowfoxGenerated.classificationOperationName

class CegisLoopTest extends CatsEffectSuite:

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

  private def llmResp(text: String, in: Int = 100, out: Int = 200): LlmResponse =
    LlmResponse(text, TokenUsage(in, out), "claude-sonnet-4-6")

  private val postcondError =
    VerifierError(
      category = "postcondition_violation",
      message = "a postcondition could not be proved",
      line = Some(7),
      column = Some(10)
    )

  private def failingRun(opName: String, errs: List[VerifierError]): VerifierRun =
    MockDafnyVerifier.run(List(MockDafnyVerifier.errors(opName, errs)))

  private val correctRun: String => VerifierRun =
    name => MockDafnyVerifier.run(List(MockDafnyVerifier.correct(name)))

  test("verifies on first try"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.succeeding(validBody, model = "claude-sonnet-4-6")
          verifier <-
            MockDafnyVerifier.of(List(Right(correctRun(classificationOperationName(c)))))
          tracker   <- Tracker.empty
          loop       = new CegisLoop(provider, verifier, None, tracker, CegisBudget.Default)
          out       <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
          provCalls <- provider.calls
          verCalls  <- verifier.calls
        yield out match
          case CegisOutcome.Verified(body, _, iter, _) =>
            assertEquals(iter, 1)
            assert(body.contains("st.count := st.count + 1"))
            assertEquals(provCalls.length, 1)
            assertEquals(verCalls.length, 1)
          case other => fail(s"expected Verified, got $other")

  test("verifies after 2 repair iterations (3-iteration AC for URL shortener Shorten)"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.of(
                        List(
                          Right(llmResp(brokenBody)),
                          Right(llmResp(brokenBody)),
                          Right(llmResp(validBody))
                        )
                      )
          verifier <- MockDafnyVerifier.of(
                        List(
                          Right(failingRun(classificationOperationName(c), List(postcondError))),
                          Right(failingRun(
                            classificationOperationName(c),
                            List(postcondError.copy(line = Some(8)))
                          )),
                          Right(correctRun(classificationOperationName(c)))
                        )
                      )
          tracker   <- Tracker.empty
          loop       = new CegisLoop(provider, verifier, None, tracker, CegisBudget.Default)
          out       <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
          provCalls <- provider.calls
        yield out match
          case CegisOutcome.Verified(_, _, iter, history) =>
            assertEquals(iter, 3)
            assertEquals(provCalls.length, 3)
            assertEquals(history.records.length, 3)
            val secondPrompt = provCalls(1).userMessage
            assert(secondPrompt.contains("FAILED"), "repair prompt marks previous as FAILED")
            assert(
              secondPrompt.contains("postcondition_violation"),
              "repair prompt embeds error category"
            )
            assert(
              secondPrompt.contains("st.count := st.count"),
              "repair prompt embeds previous body verbatim"
            )
          case other => fail(s"expected Verified, got $other")

  test("aborts when iteration budget is exhausted"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.of(
                        List(Right(llmResp(brokenBody)), Right(llmResp(brokenBody)))
                      )
          verifier <-
            MockDafnyVerifier.of(
              List(
                Right(failingRun(classificationOperationName(c), List(postcondError))),
                Right(failingRun(
                  classificationOperationName(c),
                  List(postcondError.copy(line = Some(99)))
                ))
              )
            )
          tracker <- Tracker.empty
          loop = new CegisLoop(
                   provider,
                   verifier,
                   None,
                   tracker,
                   CegisBudget.Default.copy(maxIterations = 2, repeatedErrorThreshold = 99)
                 )
          out <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
        yield out match
          case CegisOutcome.Aborted(AbortReason.BudgetExhausted(BudgetKind.MaxIterations), _, h2) =>
            assertEquals(h2.records.length, 2)
          case other => fail(s"expected BudgetExhausted, got $other")

  test("aborts on repeated identical errors (stuck detector)"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.of(List.fill(8)(Right(llmResp(brokenBody))))
          verifier <-
            MockDafnyVerifier.of(
              List.fill(8)(Right(failingRun(classificationOperationName(c), List(postcondError))))
            )
          tracker <- Tracker.empty
          loop = new CegisLoop(
                   provider,
                   verifier,
                   None,
                   tracker,
                   CegisBudget.Default.copy(repeatedErrorThreshold = 3)
                 )
          out <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
        yield out match
          case CegisOutcome.Aborted(AbortReason.StuckOnSameError(err, n), _, _) =>
            assertEquals(err.category, "postcondition_violation")
            assertEquals(n, 3)
          case other => fail(s"expected StuckOnSameError, got $other")

  test("aborts when provider fails mid-loop"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.of(
                        List(
                          Right(llmResp(brokenBody)),
                          Left(ProviderError("connection reset"))
                        )
                      )
          verifier <-
            MockDafnyVerifier.of(
              List(Right(failingRun(classificationOperationName(c), List(postcondError))))
            )
          tracker <- Tracker.empty
          loop     = new CegisLoop(provider, verifier, None, tracker, CegisBudget.Default)
          out     <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
        yield out match
          case CegisOutcome.Aborted(AbortReason.ProviderFailed(perr, atIter), lastBody, history) =>
            assertEquals(atIter, 2)
            assertEquals(history.records.length, 1)
            assert(history.unconfirmed.exists(_.costUsd > 0))
            assert(lastBody.exists(_.contains("st.count := st.count;")))
            assert(perr.message.contains("connection reset"))
          case other => fail(s"expected ProviderFailed, got $other")

  test("contract-weakening responses retry and stop on the repeated-error threshold"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        val weakened =
          """```dafny
            |method Increment(st: ServiceState)
            |  requires ServiceStateInv(st)
            |  ensures st.count >= old(st.count)
            |  ensures ServiceStateInv(st)
            |  modifies st
            |{
            |  st.count := st.count + 1;
            |}
            |```""".stripMargin
        val resp = LlmResponse(weakened, TokenUsage(100, 200), "claude-sonnet-4-6")
        for
          provider <- MockProvider.of(List.fill(4)(Right(resp)))
          verifier <-
            MockDafnyVerifier.of(List(Right(correctRun(classificationOperationName(c)))))
          tracker <- Tracker.empty
          loop     = new CegisLoop(provider, verifier, None, tracker, CegisBudget.Default)
          out     <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
        yield out match
          case CegisOutcome.Aborted(AbortReason.StuckOnSameError(err, seen), _, history) =>
            assertEquals(err.category, "malformed_response")
            assertEquals(seen, CegisBudget.Default.repeatedErrorThreshold)
            assertEquals(history.records.length, CegisBudget.Default.repeatedErrorThreshold)
          case other => fail(s"expected StuckOnSameError on malformed responses, got $other")

  test("verifier backend failure (e.g. dafny crash) propagates as VerifierBackendFailure"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.succeeding(validBody, model = "claude-sonnet-4-6")
          verifier <- MockDafnyVerifier.of(List(Left("dafny: segfault")))
          tracker  <- Tracker.empty
          loop      = new CegisLoop(provider, verifier, None, tracker, CegisBudget.Default)
          out      <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
        yield out match
          case CegisOutcome.Aborted(AbortReason.VerifierBackendFailure(msg, atIter), _, _) =>
            assertEquals(atIter, 1)
            assert(msg.contains("segfault"))
          case other => fail(s"expected VerifierBackendFailure, got $other")

  private def withCache(body: Cache => IO[Unit]): IO[Unit] =
    Fixtures.tempDir("cegis-cache-").use(dir => Cache.make(dir).flatMap(body))

  test("a cache hit rechecks the exact program without a provider call or charge"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap: (c, h, skel) =>
      withCache: cache =>
        val req = SynthRequest(c, h, skel, "claude-sonnet-4-6")
        for
          provider <- MockProvider.succeeding(validBody, model = req.model)
          verifier <- MockDafnyVerifier.of(List.fill(2)(Right(correctRun(h.name))))
          tracker  <- Tracker.empty
          loop      = new CegisLoop(provider, verifier, Some(cache), tracker, CegisBudget.Default)
          first    <- loop.run(req)
          noBudget =
            new CegisLoop(provider, verifier, Some(cache), tracker, CegisBudget(maxCostUsd = 0))
          second    <- noBudget.run(req)
          provCalls <- provider.calls
          verCalls  <- verifier.calls
          records   <- tracker.all
        yield (first, second) match
          case (CegisOutcome.Verified(_, original, _, _), CegisOutcome.Verified(_, replay, 0, _)) =>
            assertEquals(original, replay)
            assertEquals(verCalls, List(original, original))
            assertEquals(provCalls.length, 1)
            assertEquals(
              records.lastOption,
              Some(CallRecord(h.name, req.model, TokenUsage(0, 0), Some(0.0), cached = true))
            )
          case other => fail(s"expected two verified results, got $other")

  List("predicate", "helper", "body", "toolchain", "missing method", "skeleton").foreach: change =>
    test(s"a cache hit fails closed after a change to the $change"):
      Fixtures.loadHeader("safe_counter", "Increment").flatMap: (c, h, skel) =>
        withCache: cache =>
          val req       = SynthRequest(c, h, skel, "claude-sonnet-4-6")
          val key       = Cache.keyFor(h, req.model, req.temperature)
          val helper    = "lemma Bad() ensures false {}"
          val candidate = if change == "helper" then s"$helper\nmethod Increment()" else ""
          val body      = if change == "body" then "st.count := 0;" else "st.count := st.count + 1;"
          val kind      = if change == "skeleton" then CacheOutcome.Skeleton else CacheOutcome.Verified
          val entry =
            CacheEntry(candidate, body, TokenUsage(10, 5), req.model, SynthPromptVersion, kind)
          val context = change match
            case "predicate"      => skel.replace("st.count >= 0", "st.count > 7")
            case "missing method" => ""
            case _                => skel
          val result = change match
            case "toolchain" => Left("unable to run the selected Dafny")
            case "helper" => Right(MockDafnyVerifier.run(List(
                MockDafnyVerifier.correct(h.name),
                MockDafnyVerifier.errors("Bad (correctness)", List(postcondError))
              )))
            case _ => Right(failingRun(h.name, List(postcondError)))
          for
            _        <- cache.store(key, entry)
            provider <- MockProvider.of(Nil)
            verifier <- MockDafnyVerifier.of(List(result))
            tracker  <- Tracker.empty
            loop      = new CegisLoop(provider, verifier, Some(cache), tracker, CegisBudget.Default)
            outcome  <- loop.run(req.copy(skeleton = context))
            calls    <- verifier.calls
            requests <- provider.calls
          yield
            assertEquals(requests.length, 0)
            (change, outcome) match
              case ("missing method", CegisOutcome.Aborted(_: AbortReason.SpliceFailed, _, _)) =>
                assertEquals(calls.length, 0)
              case (
                    "toolchain",
                    CegisOutcome.Aborted(_: AbortReason.VerifierBackendFailure, _, _)
                  ) =>
                assertEquals(calls.length, 1)
              case ("skeleton", CegisOutcome.Aborted(_: AbortReason.CachedBodyRejected, _, _)) =>
                assertEquals(calls.length, 0)
              case (_, CegisOutcome.Aborted(_: AbortReason.CachedBodyRejected, _, _)) =>
                val expected = FileAssembly.splice(
                  context,
                  h.name,
                  body,
                  if change == "helper" then helper else ""
                )
                assertEquals(calls, expected.toOption.toList)
                if change == "predicate" then assertNotEquals(context, skel)
              case other => fail(s"unexpected cache outcome: $other")

  test("withHints=true threads category-matched snippets into the repair prompt"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.of(
                        List(Right(llmResp(brokenBody)), Right(llmResp(validBody)))
                      )
          verifier <- MockDafnyVerifier.of(
                        List(
                          Right(failingRun(classificationOperationName(c), List(postcondError))),
                          Right(correctRun(classificationOperationName(c)))
                        )
                      )
          tracker <- Tracker.empty
          loop = new CegisLoop(
                   provider,
                   verifier,
                   None,
                   tracker,
                   CegisBudget.Default,
                   dafnyTimeoutSec = 60,
                   withHints = true
                 )
          _         <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
          provCalls <- provider.calls
        yield
          assert(
            provCalls.length >= 2,
            s"expected at least one repair call, got ${provCalls.length}"
          )
          val repair = provCalls(1).userMessage
          assert(repair.contains("Suggested Patterns"), "repair prompt has hints section")
          assert(repair.contains("postcondition_capture_old"), "first hint is injected")

  test("withHints=false (default) means no hints in the repair prompt"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.of(
                        List(Right(llmResp(brokenBody)), Right(llmResp(validBody)))
                      )
          verifier <- MockDafnyVerifier.of(
                        List(
                          Right(failingRun(classificationOperationName(c), List(postcondError))),
                          Right(correctRun(classificationOperationName(c)))
                        )
                      )
          tracker   <- Tracker.empty
          loop       = new CegisLoop(provider, verifier, None, tracker, CegisBudget.Default)
          _         <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
          provCalls <- provider.calls
        yield
          val repair = provCalls(1).userMessage
          assert(!repair.contains("Suggested Patterns"), "no hints injected when flag off")

  List("unknown-model", "gpt-5-unpriced").foreach: model =>
    test(s"no provider call without a price for $model"):
      Fixtures.loadHeader("safe_counter", "Increment").flatMap: (c, h, skel) =>
        for
          provider <- MockProvider.of(Nil)
          verifier <- MockDafnyVerifier.of(Nil)
          tracker  <- Tracker.empty
          loop      = new CegisLoop(provider, verifier, None, tracker, CegisBudget.Default)
          result   <- loop.run(SynthRequest(c, h, skel, model))
          _        <- provider.calls.map(_.size).assertEquals(0)
        yield result match
          case CegisOutcome.Aborted(AbortReason.UnpricedModel(name), _, _) =>
            assertEquals(name, model)
          case other => fail(s"expected an unpriced model, got $other")

  List("exact", "short by one input token", "short by one output token", "short by one cent").foreach:
    label =>
      test(s"preflight checks the complete request before a provider call: $label"):
        Fixtures.loadHeader("safe_counter", "Increment").flatMap: (c, h, skel) =>
          val req    = SynthRequest(c, h, skel, "claude-sonnet-4-6")
          val prompt = PromptBuilder.initial(c, h, skel, req.strategy)
          val estimate = Pricing.estimate(LlmRequest(
            prompt.system,
            prompt.user,
            req.model,
            req.maxTokens,
            req.temperature
          )).getOrElse(fail("missing price"))
          val budget = CegisBudget(
            maxCostUsd = estimate.costUsd - (if label == "short by one cent" then 0.01 else 0.0),
            maxInputTokens =
              estimate.usage.inputTokens.toLong - (if label == "short by one input token" then 1
                                                   else 0),
            maxOutputTokens =
              req.maxTokens.toLong - (if label == "short by one output token" then 1 else 0)
          )
          for
            provider <- MockProvider.succeeding(validBody, model = req.model)
            verifier <- MockDafnyVerifier.of(List(Right(correctRun(h.name))))
            tracker  <- Tracker.empty
            result   <- new CegisLoop(provider, verifier, None, tracker, budget).run(req)
            calls    <- provider.calls
            summary  <- tracker.summary
          yield
            if label == "exact" then
              assertEquals(calls.size, 1)
              assert(result.isInstanceOf[CegisOutcome.Verified])
              assertEquals(summary.estimatedUsd, estimate.costUsd)
              assertEquals(summary.totalUsd, 0.0033)
              assertEquals(summary.unconfirmedUsd, 0.0)
            else
              assertEquals(calls.size, 0)
              assertEquals(summary.estimatedUsd, 0.0)
              assertEquals(summary.totalUsd, 0.0)

  test("a repair must fit the remaining output allowance"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap: (c, h, skel) =>
      val req = SynthRequest(c, h, skel, "claude-sonnet-4-6")
      val cap = CegisBudget(maxOutputTokens = req.maxTokens + 199L)
      for
        provider <- MockProvider.of(List(Right(llmResp(brokenBody)), Right(llmResp(validBody))))
        verifier <- MockDafnyVerifier.of(List(Right(failingRun(h.name, List(postcondError)))))
        tracker  <- Tracker.empty
        outcome  <- new CegisLoop(provider, verifier, None, tracker, cap).run(req)
        _        <- provider.calls.map(_.size).assertEquals(1)
      yield outcome match
        case CegisOutcome.Aborted(AbortReason.BudgetExhausted(BudgetKind.OutputTokens), _, _) => ()
        case other                                                                            => fail(s"expected an output budget failure, got $other")

  test("aborts on cost cap"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap:
      case (c, h, skel) =>
        for
          provider <- MockProvider.of(
                        List.fill(5)(Right(llmResp(brokenBody, in = 1_000_000, out = 1_000_000)))
                      )
          verifier <-
            MockDafnyVerifier.of(
              List.fill(5)(Right(failingRun(classificationOperationName(c), List(postcondError))))
            )
          tracker <- Tracker.empty
          loop = new CegisLoop(
                   provider,
                   verifier,
                   None,
                   tracker,
                   CegisBudget.Default.copy(maxCostUsd = 0.001, repeatedErrorThreshold = 99)
                 )
          out <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
        yield out match
          case CegisOutcome.Aborted(AbortReason.BudgetExhausted(kind), _, _) =>
            assert(
              kind == BudgetKind.Cost
                || kind == BudgetKind.InputTokens
                || kind == BudgetKind.OutputTokens,
              s"expected a token/cost cap, got $kind"
            )
          case other => fail(s"expected BudgetExhausted, got $other")

  test("an unpriced response keeps reported tokens and the reservation separate"):
    Fixtures.loadHeader("safe_counter", "Increment").flatMap: (c, h, skel) =>
      for
        provider <-
          MockProvider.of(List(Right(llmResp(validBody).copy(model = "unexpected-model"))))
        verifier <- MockDafnyVerifier.of(Nil)
        tracker  <- Tracker.empty
        loop      = new CegisLoop(provider, verifier, None, tracker, CegisBudget.Default)
        outcome  <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
        summary  <- tracker.summary
      yield
        assertEquals(summary.inputTokens, 100L)
        assertEquals(summary.outputTokens, 200L)
        assertEquals(summary.unpricedCalls, 1)
        assert(summary.unconfirmedUsd > 0)
        assertEquals(summary.totalUsd, summary.unconfirmedUsd)
        outcome match
          case CegisOutcome.Aborted(AbortReason.UnpricedModel("unexpected-model"), _, _) => ()
          case other                                                                     => fail(s"expected unpriced model, got $other")

  List("verified", "helper_failed", "ambiguous", "last_iteration", "backend").foreach: mode =>
    test(s"localized assertions respect the original contract and budget ($mode)"):
      Fixtures.loadHeader("safe_counter", "Increment").flatMap:
        case (c, h, skel) =>
          val clause = "ensures st.count == old(st.count) + 1"
          val line   = skel.linesIterator.indexWhere(_.trim == clause) + 1
          val error  = postcondError.copy(line = Some(line), relatedClause = Some(clause))
          val errors =
            if mode == "ambiguous" then List(error, error.copy(line = None)) else List(error)
          val failRun = failingRun("Increment", errors)
          val ok      = correctRun("Increment")
          val helper = MockDafnyVerifier.run(List(
            MockDafnyVerifier.correct("Increment"),
            MockDafnyVerifier.errors("Helper", List(error))
          ))
          val runs =
            if mode == "helper_failed" then List(failRun, helper, ok) else List(failRun, ok)
          val budget =
            CegisBudget.Default.copy(maxIterations = if mode == "last_iteration" then 2 else 3)
          for
            provider <- MockProvider.of(List.fill(2)(Right(llmResp(validBody))))
            verifier <- MockDafnyVerifier.of(if mode == "backend" then
                          List(Right(failRun), Left("not available"))
                        else runs.map(Right(_)))
            tracker  <- Tracker.empty
            loop      = new CegisLoop(provider, verifier, None, tracker, budget, withHints = true)
            result   <- loop.run(SynthRequest(c, h, skel, "claude-sonnet-4-6"))
            requests <- provider.calls
            checks   <- verifier.calls
          yield
            val accepted  = mode == "verified"
            val attempted = mode == "helper_failed" || accepted
            assertEquals(checks.size, runs.size)
            assertEquals(requests.size, if accepted || mode == "backend" then 1 else 2)
            assertEquals(result.history.records.map(_.iteration), (1 to checks.size).toList)
            result match
              case CegisOutcome.Aborted(AbortReason.VerifierBackendFailure(_, 2), last, _)
                  if mode == "backend" =>
                assert(!last.exists(_.contains("assert st.count")))
              case CegisOutcome.Verified(body, program, i, hist) =>
                assert(mode != "backend")
                assertEquals(i, runs.size)
                assertEquals(hist.localization.map(_.verified), Option.when(attempted)(accepted))
                assertEquals(body.contains("assert st.count == old(st.count) + 1;"), accepted)
                assert(program.contains(clause))
                assertEquals(hist.records.map(_.usage.outputTokens).sum, requests.size * 200)
              case _ => fail("expected verified operation")
