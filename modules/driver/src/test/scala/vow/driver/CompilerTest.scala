package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Compare
import vow.Problem
import vow.Verify

import java.nio.file.Files

class CompilerTest extends CatsEffectSuite:

  private def check(source: String): Verify.Checked =
    Samples.check(source).fold(errors => fail(errors.mkString("\n")), identity)

  private def errors(source: String): List[Problem] =
    Samples.check(source).fold(identity, _ => fail("unexpectedly accepted program"))

  private val edits = List(
    ("wrong edition", "edition 1", "edition 8", "V002"),
    ("duplicate type", "key Job", "key Job key Job", "V101"),
    ("reversed bounds", "1..999", "999..1", "V103"),
    ("missing type", "places: Places", "places: Missing", "V104"),
    ("identity must be a key", "by Job", "by Places", "V105"),
    ("sink direction", "emit Booking.Trace", "emit Carrier.Accepted", "V106"),
    ("missing field", "Desk.Open(places, cents)", "Desk.Open(places)", "V107"),
    ("nominal comparison", "approved == revision", "approved == cents", "V110"),
    ("invalid constant", "revision = 1", "revision = 0", "V111"),
    ("missing input", "cents = price", "cents = unknown", "V113"),
    ("new event", "source Clock = Timeout", "source Clock = Timeout | Later", "V201"),
    ("two handlers", "on Clock.Timeout", "on Clock.Timeout -> Closed on Clock.Timeout", "V203"),
    ("stale approval", "when approved == revision", "when approved != revision", "V204"),
    (
      "wrong price",
      "on Carrier.Accepted(revision as reply) when reply == revision",
      "on Carrier.Accepted(revision as reply) when reply != revision",
      "V204"
    ),
    ("dead guard", "next > revision", "next > next", "V205"),
    ("no default", "otherwise reject NotApplicable", "", "V001")
  )

  edits.foreach: (label, from, to, code) =>
    test(label):
      Samples.read(Samples.first).map: original =>
        val problems = errors(original.replace(from, to))
        assert(problems.exists(_.code == code), problems)
        assert(problems.forall(p => p.at.line > 0 && p.at.column > 0))

  test("independent type errors survive the same check"):
    Samples.read(Samples.first).map: s =>
      val broken =
        s.replace("cents = price", "cents = missing").replace("revision = 1", "revision = 0")
      assertEquals(errors(broken).map(_.code).sorted, List("V111", "V113"))

  test("a schema change requires an explicit migration"):
    Samples.read(Samples.first).map: s =>
      val report = Compare(check(s), check(s.replace("1..999", "1..500")), Verify.DefaultBudget)
      assertEquals(report.left.toOption.map(_.code), Some("V303"))

  test("old work can break even if the new version never opens that case"):
    for
      a <- Samples.read(Samples.first)
      b <- Samples.read(Samples.second)
    yield
      val changed = b.replace(
        "expect Carrier.Accepted(revision as reply) when reply == revision\n      -> Sent(cents) emit Customer.Quote(cents, revision)",
        ""
      )
        .replace(
          "when reply == revision\n      -> Sent",
          "when reply == revision and places == 1\n      -> Sent"
        )
      val diff =
        Compare(check(a), check(changed), Verify.DefaultBudget).fold(p => fail(p.message), identity)
      assert(diff.broken, diff.render)
      List("A previous expectation failed.", "Checking(places=2", "1. Desk.Open", "Clock.Timeout").foreach:
        part =>
          assert(diff.render.contains(part), diff.render)

  test("inspect resolves the contract before costly or failing checks"):
    Samples.scratch.use: folder =>
      val path = folder.resolve("pending.vow")
      for
        source <- Samples.read(Samples.first)
        _ <- IO.blocking(Files.writeString(
               path,
               source.replace("source Clock = Timeout", "source Clock = Timeout | Later")
             ))
        description <- Main.execute(List("inspect", path.toString))
        check       <- Main.execute(List("check", path.toString))
        _ <-
          IO.blocking(Files.writeString(path, source.replace("places: Places", "places: Unknown")))
        invalid <- Main.execute(List("inspect", path.toString))
      yield
        assertEquals(description.status, 0)
        List(
          "TYPED",
          "process Quote by Job",
          "type Places = Int[1..2]",
          "source Clock.Later",
          "No handler for Clock.Later",
          "Review / Desk.Approve",
          "otherwise reject NotApplicable",
          "have not been verified",
          "SHA-256 "
        ).foreach: part =>
          assert(description.ascii.contains(part), description.ascii)
        assertEquals(check.status, 1)
        assert(check.ascii.contains("V201"))
        assertEquals(invalid.status, 1)
        assert(invalid.ascii.contains("V104"))

  test("syntax errors still block experimental builds"):
    Samples.scratch.use: folder =>
      val path = folder.resolve("bad.vow")
      IO.blocking(Files.writeString(path, "edition 1\nmodule Bad version 1\n\u00e9")) >>
        Main.execute(List("build", path.toString, "--out", folder.toString, "--experimental")).map:
          result =>
            assertEquals(result.status, 1)
            assert(result.ascii.forall(_ <= 127))

  test("unknown proofs require opt-in and an explicitly labelled artifact"):
    Samples.scratch.use: folder =>
      val args = List("build", Samples.first, "--out", folder.toString, "--budget", "1")
      for
        denied <- Main.execute(args)
        exists <- IO.blocking(Files.exists(folder.resolve("QuoteDecision.scala")))
        trial  <- Main.execute(args :+ "--experimental")
        module <- Samples.read(folder.resolve("QuoteExperimentalDecision.scala").toString)
      yield
        assertEquals(denied.status, 3)
        assert(!exists)
        assertEquals(trial.status, 0)
        assert(module.contains("EXPERIMENTAL"))
        assert(module.contains("V202"))
        assert(!trial.ascii.contains("Checks.scala"))

  test("test emission includes fallback routes and preserves earlier checks on failure"):
    Samples.scratch.use: folder =>
      val fixture = "modules/driver/src/test/resources/ordered.vow"
      val path    = folder.resolve("PairDecisionChecks.scala").toString
      val args    = List("emit-tests", fixture, "-o", folder.toString, "--budget")
      for
        _       <- Main.execute(args :+ "12").map(_.status).assertEquals(0)
        suite   <- Samples.read(path)
        limited <- Main.execute(args :+ "11")
        unknown <- Main.execute(args :+ "1")
        _       <- Samples.read(path).assertEquals(suite)
      yield
        assertEquals(suite.linesIterator.count(_.startsWith("    expect(")), 12)
        assert(suite.contains("12 decision tests passed"))
        assert(!suite.contains("java."))
        assertEquals(limited.status, 3)
        assert(limited.ascii.contains("V206"))
        assertEquals(unknown.status, 3)
        assert(unknown.ascii.contains("V202"))

  test("a failed check file prevents replacement of the decision"):
    Samples.scratch.use: folder =>
      val decision = folder.resolve("PairDecision.scala")
      val tests    = folder.resolve("PairDecisionChecks.scala")
      val args =
        List("build", "modules/driver/src/test/resources/ordered.vow", "-o", folder.toString)
      for
        _      <- IO.blocking(Files.writeString(decision, "last build"))
        _      <- IO.blocking(Files.createDirectory(tests))
        denied <- Main.execute(args)
        _      <- Samples.read(decision.toString).assertEquals("last build")
      yield
        assertEquals(denied.status, 4)
        assert(denied.ascii.contains("PairDecisionChecks.scala"))

  test("a process with no inline claims gets no expectation certificate"):
    Samples.scratch.use: folder =>
      val file = "modules/driver/src/test/resources/ordered.vow"
      val args = List("build", file, "--proof", "--out", folder.toString)
      Main.execute(args).map: result =>
        assertEquals(result.status, 0, result)
        assert(!result.text.contains("_Expectations.thy"))

  test("a proof reads the Scala method beside it and preserves the generated checks"):
    Samples.scratch.use: folder =>
      val args = List("build", Samples.second, "--proof", "--out", folder.toString)
      for
        result  <- Main.execute(args)
        _       <- IO(assertEquals(result.status, 0, result))
        source  <- Samples.read(Samples.second)
        _       <- Samples.read(folder.resolve("Vow_QuoteDecision.vowsrc").toString).assertEquals(source)
        proof   <- Samples.read(folder.resolve("Vow_QuoteDecision.thy").toString)
        claims  <- Samples.read(folder.resolve("Vow_QuoteDecision_Expectations.thy").toString)
        bridge  <- Samples.read(folder.resolve("QuoteDecision.scala").toString)
        native  <- Samples.read(folder.resolve("Vow_QuoteDecision_Native.thy").toString)
        asm     <- Samples.read(folder.resolve("QuoteDecision.S").toString)
        tests   <- Samples.read(folder.resolve("QuoteDecisionChecks.scala").toString)
        invalid <- Main.execute(args :+ "--experimental")
      yield
        assertEquals(invalid.status, 2)
        assert(tests.contains("QuoteDecision"))
        assert(proof.contains("external_file \"QuoteDecision.scala\""))
        assert(bridge.contains("def decideWith("))
        assert(claims.contains("length (filter is_claim rules) = 3"))
        assert(claims.contains("checked_claims rules"))
        assert(claims.contains("selected_expectation[OF _ inline_claims]"))
        assert(native.contains("bridge_correct"))
        assert(native.contains("selects_AArch64"))
        assert(native.contains("selects_AMD64"))
        assert(asm.contains("vow_Freight_Desk_QuoteDecision_select"))
        assert(proof.contains("source_correct"))
        assert(proof.contains("Rule True"))
        assert(proof.contains("external_file \"Vow_QuoteDecision.vowsrc\""))
        assert(proof.forall(_.toInt <= 127))

  test("rebuilding a module and its tests produces identical bytes"):
    Samples.scratch.use: folder =>
      val args  = List("build", Samples.second, "-o", folder.toString)
      val path  = folder.resolve("QuoteDecision.scala").toString
      val tests = folder.resolve("QuoteDecisionChecks.scala").toString
      for
        _      <- Main.execute(args).map(_.status).assertEquals(0)
        prior  <- Samples.read(path)
        checks <- Samples.read(tests)
        _      <- Main.execute(args).map(_.status).assertEquals(0)
        _      <- Samples.read(path).assertEquals(prior)
        _      <- Samples.read(tests).assertEquals(checks)
      yield ()
