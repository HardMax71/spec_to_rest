package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Migration
import vow.Verify
import vow.syntax.Parser

import java.nio.file.Files

class MigrationTest extends CatsEffectSuite:
  private val previous = "examples/loans/v1.vow"
  private val current  = "examples/loans/v2.vow"
  private val path     = "examples/loans/upgrade.vow"

  private val model = """edition 1
    |module Test.Tick version 1
    |key Id
    |type Count = Int[1..99]
    |source Timer = Open | Tick(count: Count)
    |process Counter by Id {
    |  state Ready | Done
    |  start Timer.Open -> Ready
    |  in Ready { on Timer.Tick(count) -> Done }
    |  otherwise reject Stale
    |}""".stripMargin
  private val next   = model.replace("version 1", "version 2")
  private val header = "edition 1 module Test.Tick version 1 -> 2 process Counter"

  private def check(source: String): Verify.Checked =
    Samples.check(source).fold(errors => fail(errors.mkString(", ")), identity)

  private def verify(after: String, rules: String = ""): Migration.Result =
    val result = Parser.migration(s"$header { $rules }").flatMap: spec =>
      Migration.check(check(model), check(after), spec, Verify.DefaultBudget)
    result.fold(errors => fail(errors.mkString(", ")), identity)

  private val edits = List(
    ("unknown edition", "edition 1", "edition 2", "V305"),
    ("wrong module", "Library.Loans", "Library.Other", "V305"),
    ("wrong version", "1 -> 2", "1 -> 3", "V305"),
    ("wrong process", "process Loan", "process Hold", "V305"),
    (
      "duplicate mapping",
      "state Borrowed",
      "state Closed -> Closed state Closed -> Closed state Borrowed",
      "V101"
    ),
    ("unknown state", "Borrowed", "Unknown", "V106"),
    ("wrong direction", "source Desk", "sink Desk", "V106"),
    ("unknown field", "period =", "total =", "V107"),
    ("nominal mismatch", "period = days", "period = book", "V110"),
    ("invalid default", "renewals = 0", "renewals = 2", "V111"),
    ("fabricated key", "copy = book", "copy = 1", "V112"),
    ("lossy mapping", "period = days", "period = 1", "V308"),
    ("missing state", "  state", "  // state", "V306"),
    ("missing event", "  source", "  // source", "V306"),
    ("missing pending work", "  sink", "  // sink", "V306"),
    ("trailing input", "}", "} !", "V001")
  )

  edits.foreach: (label, original, replacement, code) =>
    test(label):
      Samples.scratch.use: folder =>
        val file = folder.resolve("test.vow")
        for
          spec   <- Samples.read(path)
          _      <- IO.blocking(Files.writeString(file, spec.replace(original, replacement)))
          result <- Main.execute(List("diff", previous, current, "--migration", file.toString))
        yield
          assertEquals(result.status, 1, result.ascii)
          assert(result.ascii.contains(code), result.ascii)
          assert(result.ascii.contains(file.toString + ":"), result.ascii)
          assert(result.ascii.contains("^"), result.ascii)

  List(
    ("narrowing", next.replace("1..99", "2..99"), "1 -> 2", "", "V307"),
    ("new identity", next.replace("Id", "Other"), "1 -> 2", "", "V305"),
    ("same version", model, "1 -> 1", "", "V305"),
    ("collapsed states", next, "1 -> 2", "state Ready -> Done", "V309")
  ).foreach: (name, after, versions, rules, code) =>
    test(name):
      IO:
        val spec = Parser.migration(s"${header.replace("1 -> 2", versions)} { $rules }")
        val result =
          spec.flatMap(Migration.check(check(model), check(after), _, Verify.DefaultBudget))
        val errors = result.fold(identity, _ => fail("accepted invalid mapping"))
        assert(errors.exists(_.code == code), errors)

  test("unchanged shapes survive widening and an explicit alias"):
    IO:
      val renamed  = next.replace("1..99", "1..200").replace("count", "amount")
      val verified = verify(renamed, "source Timer.Tick(count as n) -> Timer.Tick(amount = n)")
      assert(!verified.report.broken)
      val source = verified.converter.getOrElse(fail(verified.report.render)).source
      assert(source.contains("Current.Count(saved.count)"), source)
      assert(!source.contains("def request("), source)

  test(
    "an added field's default partitions the old range even when both programs lack that literal"
  ):
    IO:
      val changed = next.replace("count: Count", "count: Count, cutoff: Count")
        .replace("Tick(count) ->", "Tick(count, cutoff) when count != cutoff ->")
      val result = verify(changed, "source Timer.Tick(count) -> Timer.Tick(count, cutoff = 52)")
      assert(result.report.broken)
      assert(result.report.render.contains("Timer.Tick(count=52)"), result.report.render)
      assert(result.converter.isEmpty)

  test("a new handler can change what an old fallback did"):
    IO:
      val changed = next.replace("otherwise", "in Done { on Timer.Open -> Ready } otherwise")
      val result  = verify(changed)
      assert(result.report.broken)
      assert(
        result.report.render.contains("State     Done\n  Event     Timer.Open"),
        result.report.render
      )
      assert(result.report.render.contains("Expected  Reject with Stale"), result.report.render)

  test("changed defaults are compared even on routes without any rule"):
    IO:
      val result = verify(next.replace("Stale", "Busy"))
      assert(result.report.broken)
      assert(
        result.report.render.contains("State     New case\n  Event     Timer.Tick"),
        result.report.render
      )

  test("mapping can fail on the order of pending requests alone"):
    Samples.read("modules/driver/src/test/resources/ordered.vow").map: old =>
      val changed = old.replace("version 1", "version 2")
        .replace(
          "item = left) emit Log.Entry(item = right",
          "item = right) emit Log.Entry(item = left"
        )
      val spec = Parser.migration("edition 1 module Test.Order version 1 -> 2 process Pair {}")
      val result =
        spec.flatMap(Migration.check(check(old), check(changed), _, Verify.DefaultBudget))
          .fold(errors => fail(errors.mkString(", ")), identity)
      assert(result.report.broken)
      assert(result.converter.isEmpty)
      assert(result.report.render.contains("request Log.Entry"), result.report.render)

  test("a removed expectation still blocks publication and shows how to replay the old case"):
    Samples.scratch.use: folder =>
      val target    = folder.resolve("LoanMigrationV1ToV2.scala")
      val candidate = folder.resolve("changed.vow")
      val command =
        List("emit-migration", previous, candidate.toString, path, "-o", folder.toString)
      for
        source <- Samples.read(current)
        changed = source.linesIterator.filterNot(_.contains("expect ")).mkString("\n").replace(
                    "when seen == copy",
                    "when seen != copy"
                  )
        _        <- IO.blocking(Files.writeString(candidate, changed))
        _        <- IO.blocking(Files.writeString(target, "previous build"))
        result   <- Main.execute(command)
        original <- Samples.read(target.toString)
      yield
        assertEquals(result.status, 1, result.ascii)
        assertEquals(original, "previous build")
        List(
          "The migration breaks an existing guarantee.",
          "A previous expectation failed.",
          "1. Desk.Open",
          "After translating the input\n  State     Active",
          "Expected  Reject with OutOfOrder",
          "After     Move to Closed"
        ).foreach: part =>
          assert(result.ascii.contains(part), result.ascii)
        assert(result.ascii.forall(c => c == '\n' || (c >= ' ' && c <= '~')))

  test("the combined comparison has its own budget"):
    IO:
      val before = model.replace("Tick(count) ->", "Tick(count) when count == 20 ->")
      val after  = next.replace("Tick(count) ->", "Tick(count) when count == 40 ->")
      val result = Parser.migration(s"$header {}").flatMap: spec =>
        Migration.check(check(before), check(after), spec, 4)
      val errors = result.fold(identity, _ => fail("skipped the combined input budget"))
      assertEquals(errors.map(_.code), List("V304"))

  test("emit-migration writes the converter and its standalone checks together"):
    Samples.scratch.use: folder =>
      for
        diff <- Main.execute(List("diff", previous, current, "--migration", path))
        build <-
          Main.execute(List("emit-migration", previous, current, path, "-o", folder.toString))
        file     <- Samples.read(folder.resolve("LoanMigrationV1ToV2.scala").toString)
        suite    <- Samples.read(folder.resolve("LoanMigrationV1ToV2Checks.scala").toString)
        decision <- IO.blocking(Files.exists(folder.resolve("LoanDecision.scala")))
      yield
        assertEquals(diff.status, 0, diff.ascii)
        assert(diff.ascii.startsWith("REVIEW  Library.Loans v1 -> v2"), diff.ascii)
        assertEquals(build.status, 0, build.ascii)
        assert(build.ascii.startsWith(diff.ascii + "\nBUILT "), build.ascii)
        assert(file.contains("object LoanMigrationV1ToV2:"))
        assert(!decision)
        assert(suite.contains("object LoanMigrationV1ToV2Checks:"))
        assert(suite.contains("30 migration tests passed"))
        assertEquals(suite.linesIterator.count(_.startsWith("    replay(")), 14)
        assert(suite.contains("U.request"))
        assert(suite.contains("U.fromVersion != 1 || U.toVersion != 2"))
        assert(suite.forall(c => c == '\n' || (c >= ' ' && c <= '~')))

  test("tests for a process without sinks fit exactly at the budget and fail together below it"):
    Samples.scratch.use: folder =>
      val module = folder.resolve("CounterMigrationV1ToV2.scala")
      val tests  = folder.resolve("CounterMigrationV1ToV2Checks.scala")
      for
        old       <- IO.blocking(Files.writeString(folder.resolve("a.vow"), model))
        candidate <- IO.blocking(Files.writeString(folder.resolve("b.vow"), next))
        spec      <- IO.blocking(Files.writeString(folder.resolve("upgrade.vow"), s"$header {}"))
        args = List(
                 "emit-migration",
                 old.toString,
                 candidate.toString,
                 spec.toString,
                 "-o",
                 folder.toString,
                 "--budget"
               )
        build  <- Main.execute(args :+ "13")
        suite  <- Samples.read(tests.toString)
        _      <- IO.blocking(Files.writeString(module, "old code"))
        _      <- IO.blocking(Files.writeString(tests, "old checks"))
        denied <- Main.execute(args :+ "12")
        _      <- Samples.read(module.toString).assertEquals("old code")
        _      <- Samples.read(tests.toString).assertEquals("old checks")
      yield
        assertEquals(build.status, 0, build.ascii)
        assert(suite.contains("13 migration tests passed"), suite)
        assert(!suite.contains("U.request"))
        assertEquals(denied.status, 3, denied.ascii)
        assert(denied.ascii.contains("upgrade.vow:1:"), denied.ascii)
        assert(denied.ascii.contains("V206"), denied.ascii)

  test("unresolved verification never writes a module"):
    Samples.scratch.use: folder =>
      val args =
        List("emit-migration", previous, current, path, "--budget", "1", "--out", folder.toString)
      Main.execute(args).flatMap: result =>
        IO.blocking:
          assertEquals(result.status, 3, result.ascii)
          assert(result.ascii.contains("V301"), result.ascii)
          assert(!Files.exists(folder.resolve("LoanMigrationV1ToV2.scala")))
