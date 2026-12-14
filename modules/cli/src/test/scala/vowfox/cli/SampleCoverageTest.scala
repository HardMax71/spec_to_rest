package vowfox.cli

import cats.effect.IO
import io.circe.Json
import munit.CatsEffectSuite
import vowfox.testgen.ClauseManifest

import java.nio.file.Files
import java.nio.file.Path
import scala.jdk.CollectionConverters.*
import scala.util.Using

class SampleCoverageTest extends CatsEffectSuite:
  private val manifest = """{"version":1,"tests":["ok","bad","skip","untouched"],"clauses":[
    |{"id":"A","generation":"generated","tests":["ok"]},
    |{"id":"B","generation":"generated","tests":["bad"]},
    |{"id":"C","generation":"generated","tests":["skip"]},
    |{"id":"D","generation":"generated","tests":["untouched"]},
    |{"id":"E","generation":"unsupported","reason":"stub","tests":[]},
    |{"id":"F","generation":"outside_model","reason":"fairness","tests":[]}
    |]}""".stripMargin

  test("a failure survives shrinking, a filtered test cannot pass, and a missing ID fails closed"):
    IO:
      val events =
        Iterator("ok\tfiltered", "ok\texecuted", "bad\tfailed", "bad\texecuted", "skip\tfiltered")
      val report = SampleCoverage.reconcile(manifest, events, List("A", "C", "unknown")).fold(
        msg => fail(msg),
        identity
      )
      val rows     = report.json.hcursor.get[List[Json]]("clauses").fold(e => fail(e.message), identity)
      val statuses = rows.flatMap(_.hcursor.get[String]("status").toOption)
      assertEquals(
        statuses,
        List("executed", "failed", "filtered", "never_reached", "unsupported", "outside_model")
      )
      assertEquals(report.gaps, List("B", "C", "D", "E"))
      assertEquals(report.missing, List("C", "unknown"))
      assert(report.failed)

  test("malformed evidence and events from stale runners cannot satisfy the gate"):
    IO:
      for event <- List("bad line", "wrong\texecuted", "ok\tnonsense") do
        assert(SampleCoverage.reconcile(manifest, Iterator.single(event), Nil).isLeft)

  test("opt-in gates use a fresh event stream and preserve the original runner failure"):
    IO.blocking:
      val root = Files.createTempDirectory("coverage-test")
      try
        val _        = Files.createDirectories(root.resolve("tests"))
        val _        = Files.writeString(root.resolve(ClauseManifest.path), manifest)
        val log      = Logger.fromFlags(verbose = false, quiet = true)
        val dest     = root.resolve("report.json")
        val required = CoverageOptions(Some(dest.toString), List("A"))
        def run(opts: CoverageOptions, lines: String, result: ExitStatus): ExitStatus =
          SampleCoverage.run(root, opts, log): events =>
            val path = events.getOrElse(fail("missing event file"))
            assertEquals(Files.size(path), 0L)
            val _ = Files.writeString(path, lines)
            result
        assertEquals(run(required, "ok\texecuted\n", ExitStatus.Ok), ExitStatus.Ok)
        assert(Files.readString(dest).contains("never_reached"))
        assertEquals(run(required, "", ExitStatus.Ok), ExitStatus.Violations)
        assertEquals(
          run(required.copy(failOnGaps = true), "ok\texecuted\n", ExitStatus.Ok),
          ExitStatus.Violations
        )
        assertEquals(run(required, "", ExitStatus.Backend), ExitStatus.Backend)
      finally
        Using.resource(Files.walk(root))(_.iterator.asScala.toList.reverse.foreach(Files.delete))
