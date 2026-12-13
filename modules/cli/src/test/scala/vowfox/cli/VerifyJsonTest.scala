package vowfox.cli

import cats.effect.IO
import io.circe.parser
import munit.CatsEffectSuite
import vowfox.verify.CheckKind
import vowfox.verify.CheckOutcome
import vowfox.verify.CheckResult
import vowfox.verify.ConsistencyReport
import vowfox.verify.DiagnosticCategory
import vowfox.verify.DiagnosticLevel
import vowfox.verify.JsonReport
import vowfox.verify.TrustLevel
import vowfox.verify.VerificationDiagnostic
import vowfox.verify.VerifierTool

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files

class VerifyJsonTest extends CatsEffectSuite:

  private val passed = CheckResult(
    "global",
    CheckKind.Global,
    VerifierTool.Z3,
    None,
    None,
    CheckOutcome.Sat,
    0.0,
    None,
    Nil,
    None,
    TrustLevel.Sound
  )

  private def unresolved(status: CheckOutcome, category: DiagnosticCategory): CheckResult =
    val level =
      if status == CheckOutcome.Skipped then DiagnosticLevel.Warning else DiagnosticLevel.Error
    val diagnostic = VerificationDiagnostic(level, category, "test", None, Nil, None, None)
    passed.copy(status = status, diagnostic = Some(diagnostic))

  private val violation  = passed.copy(status = CheckOutcome.Unsat)
  private val timeout    = unresolved(CheckOutcome.Unknown, DiagnosticCategory.SolverTimeout)
  private val backend    = unresolved(CheckOutcome.Unknown, DiagnosticCategory.BackendError)
  private val translator = unresolved(CheckOutcome.Skipped, DiagnosticCategory.TranslatorLimitation)
  private val trust      = unresolved(CheckOutcome.Skipped, DiagnosticCategory.SoundnessLimitation)
  private val alloy      = passed.copy(tool = VerifierTool.Alloy, trust = TrustLevel.BestEffort)

  List(
    ("all passed", List(passed), "passed", true, ExitStatus.Ok),
    ("bounded pass", List(alloy), "passed", true, ExitStatus.Ok),
    ("violation", List(violation), "violation", true, ExitStatus.Violations),
    ("no checks", List.empty[CheckResult], "unknown", false, ExitStatus.Violations),
    (
      "unclassified skip",
      List(passed.copy(status = CheckOutcome.Skipped)),
      "unknown",
      false,
      ExitStatus.Violations
    ),
    ("trust skip", List(trust), "trust_limit", false, ExitStatus.Trust),
    ("translation skip", List(translator), "translation_limit", false, ExitStatus.Translator),
    (
      "mixed skips",
      List(passed, trust, translator),
      "translation_limit",
      false,
      ExitStatus.Translator
    ),
    ("timeout and skip", List(translator, timeout), "unknown", false, ExitStatus.Violations),
    ("violation and skip", List(violation, trust), "violation", false, ExitStatus.Violations),
    ("violation and timeout", List(timeout, violation), "violation", false, ExitStatus.Violations),
    (
      "backend failure",
      List(violation, timeout, backend),
      "backend_error",
      false,
      ExitStatus.Backend
    )
  ).foreach:
    case (label, checks, outcome, complete, expectedExit) =>
      test(s"JSON and exit status agree for $label in either order"):
        IO:
          List(checks, checks.reverse).foreach: ordered =>
            val report = ConsistencyReport(ordered)
            val json   = JsonReport.toJson("test.spec", report, 0.0).hcursor
            val exit   = ExitStatus.forVerification(report.outcome)
            assertEquals(exit, expectedExit)
            assertEquals(json.get[String]("outcome").toOption, Some(outcome))
            assertEquals(json.get[Boolean]("complete").toOption, Some(complete))
            assertEquals(json.get[Boolean]("ok").toOption, Some(exit == ExitStatus.Ok))

  private def log: Logger =
    Logger.fromFlags(verbose = false, quiet = true)

  private def captureStdout(
      run: PrintStream => IO[ExitStatus]
  ): IO[(ExitStatus, String)] =
    IO.delay {
      val buf = new ByteArrayOutputStream()
      val ps  = new PrintStream(buf, true, "UTF-8")
      (buf, ps)
    }.flatMap: (buf, ps) =>
      run(ps).flatTap(_ => IO.delay(ps.flush()))
        .map(exit => (exit, buf.toString("UTF-8")))

  test("--json emits JSON to stdout and exits 0 on passing spec"):
    val opts = VerifyOptions(30_000L, dumpSmt = false, dumpSmtOut = None, json = true)
    captureStdout(ps => Verify.run("fixtures/spec/safe_counter.spec", opts, log, ps))
      .map: (exit, out) =>
        assertEquals(exit, ExitStatus.Ok)
        val parsed = parser.parse(out).toOption.getOrElse(fail(s"invalid JSON: $out"))
        val cur    = parsed.hcursor
        assertEquals(cur.downField("schemaVersion").as[Int].toOption, Some(3))
        assertEquals(cur.downField("ok").as[Boolean].toOption, Some(true))
        val checks = cur.downField("checks").values.getOrElse(Vector.empty).toList
        assert(checks.nonEmpty)
        // Contract: when outcome is `sat`, the diagnostic field is null — consumers rely on this
        // to distinguish passing checks from failures without looking at `status` alone.
        checks.foreach: c =>
          val status     = c.hcursor.downField("status").as[String].toOption
          val diagnostic = c.hcursor.downField("diagnostic").focus
          if status.contains("sat") then
            assertEquals(
              diagnostic,
              Some(io.circe.Json.Null),
              s"sat check had non-null diagnostic: $c"
            )
        // Schema v2: every check carries a "trust" field of "sound" | "best-effort".
        checks.foreach: c =>
          val trust = c.hcursor.downField("trust").as[String].toOption
          assert(
            trust.exists(t => t == "sound" || t == "best-effort"),
            s"missing or invalid trust field: $c"
          )

  test("--json exits 1 on failing spec, still emits valid JSON"):
    val opts = VerifyOptions(30_000L, dumpSmt = false, dumpSmtOut = None, json = true)
    captureStdout(ps => Verify.run("fixtures/spec/unsat_invariants.spec", opts, log, ps))
      .map: (exit, out) =>
        assertEquals(exit, ExitStatus.Violations)
        val parsed = parser.parse(out).toOption.getOrElse(fail(s"invalid JSON: $out"))
        assertEquals(parsed.hcursor.downField("ok").as[Boolean].toOption, Some(false))
        val categories = parsed.hcursor.downField("checks").values
          .getOrElse(Vector.empty).toList
          .flatMap(_.hcursor.downField("diagnostic").downField("category").as[String].toOption)
        assert(
          categories.contains("contradictory_invariants"),
          s"expected contradictory_invariants among $categories"
        )

  test("--json-out writes to file; stdout stays clean"):
    val acquire = IO.blocking(Files.createTempFile("verify-json-", ".json"))
    val release = (p: java.nio.file.Path) => IO.blocking(Files.deleteIfExists(p)).void
    cats.effect.Resource.make(acquire)(release).use: tmp =>
      val opts = VerifyOptions(
        30_000L,
        dumpSmt = false,
        dumpSmtOut = None,
        jsonOut = Some(tmp.toString)
      )
      captureStdout(ps => Verify.run("fixtures/spec/safe_counter.spec", opts, log, ps))
        .flatMap: (exit, out) =>
          IO.blocking(Files.readString(tmp)).map: content =>
            assertEquals(exit, ExitStatus.Ok)
            assertEquals(out, "", "stdout should be empty when --json-out is active")
            val parsed = parser.parse(content).toOption.getOrElse(fail("invalid JSON in file"))
            assertEquals(parsed.hcursor.downField("schemaVersion").as[Int].toOption, Some(3))
            assertEquals(parsed.hcursor.downField("ok").as[Boolean].toOption, Some(true))

  test("--json + --dump-smt is rejected with a clear error"):
    val opts = VerifyOptions(
      30_000L,
      dumpSmt = true,
      dumpSmtOut = None,
      json = true
    )
    captureStdout(ps => Verify.run("fixtures/spec/safe_counter.spec", opts, log, ps))
      .map: (exit, out) =>
        assertEquals(exit, ExitStatus.Violations)
        assertEquals(out, "", "no stdout output when the combination is rejected")

  test("--no-suggestions sets diagnostic.suggestion to null in JSON"):
    val opts = VerifyOptions(
      30_000L,
      dumpSmt = false,
      dumpSmtOut = None,
      json = true,
      suggestions = false
    )
    captureStdout(ps => Verify.run("fixtures/spec/unsat_invariants.spec", opts, log, ps))
      .map: (exit, out) =>
        assertEquals(exit, ExitStatus.Violations)
        val parsed = parser.parse(out).toOption.getOrElse(fail(s"invalid JSON: $out"))
        val suggestions = parsed.hcursor.downField("checks").values.getOrElse(Vector.empty).toList
          .flatMap(_.hcursor.downField("diagnostic").focus)
          .filterNot(_.isNull)
          .flatMap(_.hcursor.downField("suggestion").focus)
        assert(suggestions.nonEmpty, "expected at least one diagnostic in the report")
        suggestions.foreach: s =>
          assertEquals(
            s,
            io.circe.Json.Null,
            s"expected null suggestion when --no-suggestions; got: $s"
          )

  test("default run produces a non-null diagnostic.suggestion"):
    val opts = VerifyOptions(30_000L, dumpSmt = false, dumpSmtOut = None, json = true)
    captureStdout(ps => Verify.run("fixtures/spec/unsat_invariants.spec", opts, log, ps))
      .map: (_, out) =>
        val parsed = parser.parse(out).toOption.getOrElse(fail(s"invalid JSON: $out"))
        val nonEmpty = parsed.hcursor.downField("checks").values.getOrElse(Vector.empty).toList
          .flatMap(_.hcursor.downField("diagnostic").focus)
          .filterNot(_.isNull)
          .flatMap(_.hcursor.downField("suggestion").as[String].toOption)
          .filter(_.nonEmpty)
        assert(nonEmpty.nonEmpty, s"expected at least one non-empty suggestion; got: $out")

  test("a soundness skip makes the report incomplete and exits with the trust limit"):
    // A Seq-comprehension cardinality has no direct translation, so its checks
    // are skipped as best-effort soundness limitations. Use a self-contained spec
    // rather than a real fixture — fixtures get lifted into the subset over time
    // (e.g. auth_service is now fully verified), which would silently gut this test.
    val spec =
      """service SoundnessSkipDemo {
        |  entity Item { tag: String where len(value) >= 1 }
        |  state { items: Seq[Item] }
        |  operation Tally {
        |    input: needle: String
        |    requires:
        |      #{ i in items | i.tag = needle } < 5
        |    ensures:
        |      items' = items
        |  }
        |  invariant ok:
        |    true
        |}""".stripMargin
    val opts = VerifyOptions(30_000L, dumpSmt = false, dumpSmtOut = None, json = true)
    IO.blocking {
      val tmp = Files.createTempFile("soundness_skip", ".spec")
      Files.writeString(tmp, spec)
      tmp
    }.flatMap: tmp =>
      captureStdout(ps => Verify.run(tmp.toString, opts, log, ps))
        .guarantee(IO.blocking(Files.deleteIfExists(tmp)).void)
        .map: (exit, out) =>
          val parsed = parser.parse(out).toOption.getOrElse(fail(s"invalid JSON: $out"))
          assertEquals(exit, ExitStatus.Trust)
          assertEquals(parsed.hcursor.get[Boolean]("ok").toOption, Some(false))
          assertEquals(parsed.hcursor.get[Boolean]("complete").toOption, Some(false))
          assertEquals(parsed.hcursor.get[String]("outcome").toOption, Some("trust_limit"))
          val checks = parsed.hcursor.downField("checks").values.getOrElse(Vector.empty).toList
          val soundnessSkipped = checks.filter: c =>
            val status = c.hcursor.downField("status").as[String].toOption
            val category =
              c.hcursor.downField("diagnostic").downField("category").as[String].toOption
            status.contains("skipped") && category.contains("soundness_limitation")
          assert(
            soundnessSkipped.nonEmpty,
            s"expected at least one soundness_limitation skip; checks=$checks"
          )
          soundnessSkipped.foreach: c =>
            val primary = c.hcursor.downField("diagnostic").downField("primarySpan")
            assertEquals(primary.get[Int]("startLine").toOption, Some(7))
            assertEquals(
              c.hcursor.downField("trust").as[String].toOption,
              Some("best-effort")
            )

  test("safe_counter still passes (every check lowers; routes via extracted)"):
    val opts = VerifyOptions(30_000L, dumpSmt = false, dumpSmtOut = None, json = true)
    captureStdout(ps => Verify.run("fixtures/spec/safe_counter.spec", opts, log, ps))
      .map: (exit, out) =>
        assertEquals(exit, ExitStatus.Ok)
        val parsed = parser.parse(out).toOption.getOrElse(fail(s"invalid JSON: $out"))
        val checks = parsed.hcursor.downField("checks").values.getOrElse(Vector.empty).toList
        val nonSkipped = checks.filter: c =>
          c.hcursor.downField("status").as[String].toOption.exists(_ != "skipped")
        nonSkipped.foreach: c =>
          assertEquals(
            c.hcursor.downField("trust").as[String].toOption,
            Some("sound"),
            s"expected non-skipped check to be sound: $c"
          )

  test("--json with --explain surfaces coreSpans on unsat diagnostics"):
    val opts = VerifyOptions(
      30_000L,
      dumpSmt = false,
      dumpSmtOut = None,
      json = true,
      explain = true
    )
    captureStdout(ps => Verify.run("fixtures/spec/unsat_invariants.spec", opts, log, ps))
      .map: (exit, out) =>
        assertEquals(exit, ExitStatus.Violations)
        val parsed = parser.parse(out).toOption.getOrElse(fail("invalid JSON"))
        val cores = parsed.hcursor.downField("checks").values.getOrElse(Vector.empty).toList
          .flatMap(_.hcursor.downField("diagnostic").downField("coreSpans").values)
          .flatten
        assert(cores.nonEmpty, "expected at least one coreSpan entry when --explain is set")

  test("an unresolved guard produces a located validation error and no solver verdicts"):
    val opts = VerifyOptions(30_000L, false, None, json = true)
    captureStdout(ps => Verify.run("fixtures/lint/l02_unresolved_guard.spec", opts, log, ps))
      .map: (exit, out) =>
        assertEquals(exit, ExitStatus.Violations)
        val cur = parser.parse(out).toOption.getOrElse(fail(out)).hcursor
        assertEquals(cur.get[Boolean]("ok").toOption, Some(false))
        assertEquals(cur.get[Boolean]("complete").toOption, Some(false))
        assertEquals(cur.get[String]("outcome").toOption, Some("violation"))
        assertEquals(cur.downField("checks").values.map(_.size), Some(0))
        val entries = cur.downField("validationDiagnostics").values.toList.flatten.map(_.hcursor)
        val errors  = entries.filter(_.get[String]("level").toOption.contains("error"))
        assertEquals(errors.map(_.get[String]("code").toOption), List(Some("L02")))
        val error = errors.head
        assertEquals(
          error.get[String]("message").toOption,
          Some("undefined identifier 'paymentCaptured'")
        )
        assertEquals(error.downField("primarySpan").get[Int]("startLine").toOption, Some(12))

  test("a validation warning survives in a successful JSON report"):
    val opts = VerifyOptions(30_000L, false, None, json = true)
    captureStdout(ps => Verify.run("fixtures/lint/l03_missing_ensures_bad.spec", opts, log, ps))
      .map: (exit, out) =>
        assertEquals(exit, ExitStatus.Ok)
        val cur     = parser.parse(out).toOption.getOrElse(fail(out)).hcursor
        val warning = cur.downField("validationDiagnostics").downArray
        assertEquals(warning.get[String]("level").toOption, Some("warning"))
        assertEquals(warning.get[String]("code").toOption, Some("L03"))
        assert(cur.downField("checks").values.exists(_.nonEmpty))
