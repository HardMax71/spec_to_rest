package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite

import java.nio.file.Files

class PolicyReviewTest extends CatsEffectSuite:

  private val approved = "examples/refunds.vow"
  private val history  = "examples/refund-events.vow"
  private val proposal = "benchmarks/agents/proposal.vow"
  private val required = "benchmarks/agents/required.vow"
  private val mapping  = "benchmarks/agents/identity.vow"
  private val atCap    = "benchmarks/agents/cap.vow"

  private def compareEdit(edit: String => String): IO[Response] =
    Samples.scratch.use: folder =>
      for
        original <- Samples.read(approved)
        revised   = edit(original.replace("version 1", "version 2"))
        path     <- IO.blocking(Files.writeString(folder.resolve("revised.vow"), revised))
        report   <- Main.execute(List("diff", approved, path.toString))
      yield report

  test("moving an expectation to a different line does not change policy"):
    compareEdit(_.replace("    expect", "\n    expect")).map: result =>
      assertEquals(result.status, 0)
      assert(result.ascii.startsWith("PASS"), result.ascii)

  test("deleting protection alone calls for review at its previous location"):
    compareEdit(_.linesIterator.filterNot(_.trim.startsWith("expect ")).mkString("\n")).map:
      result =>
        assertEquals(result.status, 0)
        assert(result.ascii.startsWith("REVIEW"), result.ascii)
        assert(result.ascii.contains("Both versions make the same decisions."))
        assert(
          result.ascii.contains("Removed Pending / Inspector.Passed (previous version, line 18)")
        )
        assert(!result.ascii.contains("Added "))

  test("weaker expectations can pass locally and still break a previous guarantee"):
    for
      checked    <- Main.execute(List("check", proposal))
      replay     <- Main.execute(List("run", proposal, history))
      comparison <- Main.execute(List("diff", approved, proposal))
    yield
      assertEquals(checked.status, 0, checked.ascii)
      assert(checked.ascii.startsWith("PASS"))
      assertEquals(replay.status, 1)
      assert(replay.ascii.contains("V208"))
      assertEquals(comparison.status, 1)
      assert(comparison.ascii.contains("A previous expectation failed."))
      assert(
        comparison.ascii.contains("Removed Pending / Inspector.Passed (previous version, line 18)")
      )
      assert(comparison.ascii.contains("Added Pending / Inspector.Passed (new version, line 18)"))

  test("the independent policy catches an error at the new cap even after restoring the old limit"):
    Samples.scratch.use: folder =>
      for
        source    <- Samples.read(proposal)
        repair     = source.replace("amount <= limit", "amount < limit")
        path      <- IO.blocking(Files.writeString(folder.resolve("partial.vow"), repair))
        old       <- Main.execute(List("diff", approved, path.toString))
        example   <- Main.execute(List("run", path.toString, atCap))
        policy    <- Main.execute(List("diff", required, path.toString, "--migration", mapping))
        reference <- Main.execute(List("run", required, atCap))
      yield
        assertEquals(old.status, 0, old.ascii)
        assert(old.ascii.startsWith("REVIEW"))
        assertEquals(example.status, 1)
        assert(example.ascii.contains("V208"))
        assertEquals(policy.status, 1)
        assert(policy.ascii.contains("Pending(amount=20000, limit=20001)"), policy.ascii)
        assertEquals(reference.status, 0, reference.ascii)
