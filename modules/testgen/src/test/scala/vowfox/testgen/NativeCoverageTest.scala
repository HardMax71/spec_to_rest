package vowfox.testgen

import cats.effect.IO
import cats.effect.Resource
import com.sun.net.httpserver.HttpServer
import munit.CatsEffectSuite
import vowfox.codegen.go.StateBridgeGo
import vowfox.ir.TransitionContracts
import vowfox.parser.testutil.SpecFixtures
import vowfox.profile.ProfiledService

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

class NativeCoverageTest extends CatsEffectSuite:
  override def munitIOTimeout: Duration =
    3.minutes

  private def profile(target: String): IO[ProfiledService] =
    SpecFixtures.loadIR("lending", "runtime").map: source =>
      val lowered = TransitionContracts.lower(source).fold(e => fail(e.message), identity)
      SynthFixture.profiled(lowered, s"$target-sqlite")

  List("go-chi", "ts-express", "python-fastapi").foreach: target =>
    test(s"$target exercises the same lookup, transition and guard obligations"):
      profile(target).map: p =>
        val out = target match
          case "go-chi"     => GoBehavioral.emitFor(p)
          case "ts-express" => TsBehavioral.emitFor(p)
          case _            => Behavioral.emitFor(p)
        val tests = out.tests.map(_.name.toLowerCase)
        assertEquals(tests.distinct.size, tests.size)
        assertEquals(tests.count(_.startsWith("test_lookup_ensures_")), 3)
        assertEquals(tests.count(_.startsWith("test_reserve_ensures_")), 5)
        assert(tests.contains("test_reserve_transition_ready_to_held"), tests.toString)
        assertEquals(tests.count(_.contains("guard_")), 2)
        if target != "python-fastapi" then
          assert(tests.exists(_.contains("negative_illegal_status_")), tests.toString)
          val rejection = if target == "go-chi" then "rt.Skip()" else "status === 422"
          assert(out.tests.exists(_.body.contains(rejection)))
          assertEquals(out.skips, Nil)
        assert(!out.skips.exists(_.kind.endsWith("_pending")), out.skips.toString)

  test("native sequences reuse keys, check safety and report eventual observations"):
    for
      spec <- IO.blocking(Files.readString(Path.of("fixtures/runtime/lending.spec")))
      ir <- SpecFixtures.buildFromSource(
              "observations",
              spec.replace(
                "  operation Lookup",
                """  invariant valid: true
          |  temporal safe: always(true)
          |  temporal pending: eventually(false)
          |  operation Lookup""".stripMargin
              )
            )
    yield List(NativeTarget.Go, NativeTarget.Ts).foreach: t =>
      val go    = t.tag == "go"
      val p     = SynthFixture.profiled(ir, if go then "go-chi-sqlite" else "ts-express-sqlite")
      val trace = NativeStateful.collect(p, t)
      assert(!trace.steps.exists(_.name == "Reserve"))
      assert(trace.skips.exists(s => s.operation == "Reserve" && s.reason.contains("seed")))
      assertEquals(trace.invariants.map(_._1), List("valid", "safe"))
      assert(trace.invariants.exists(_._2.contains("always(true)")))
      assertEquals(trace.observations.map(_._1), List("pending"))
      val generated = if go then GoStateful.emitFor(p) else TsStateful.emitFor(p)
      List("keys[0]", "preState", "postState", "eventually pending observed:", "safe", "valid")
        .foreach(s => assert(generated.file.contains(s), s))

  test("native steps do not collapse two reader keys and the Go snapshot resolves Bool aliases"):
    for
      spec <- IO.blocking(Files.readString(Path.of("fixtures/runtime/lending.spec")))
      changed = spec.replace("  entity Reader", "  type Active = Bool\n  entity Reader")
                  .replace("active: Bool", "active: Active")
                  .replace("reader_id: Int, approved", "reader_id: Int, other: Int, approved")
                  .replace(
                    "reader_id in readers",
                    "reader_id in readers\n      other in readers\n      reader_id != other"
                  )
      ir <- SpecFixtures.buildFromSource("distinct-readers", changed)
    yield
      val p     = SynthFixture.profiled(ir, "go-chi-sqlite")
      val trace = NativeStateful.collect(p, NativeTarget.Go)
      assert(!trace.steps.exists(_.name == "Reserve"))
      assert(trace.skips.exists(_.reason.contains("multiple keys")), trace.skips.toString)
      assert(vowfox.codegen.go.AdminRouterGo.emit(p).contains("""asBool(row["active"])"""))

  test("the Go bridge cannot silently renumber a zero key on MySQL"):
    SpecFixtures.loadIR("lending", "runtime").map: ir =>
      List("mysql", "sqlite", "postgres").foreach: db =>
        val p      = SynthFixture.profiled(ir, s"go-chi-$db")
        val bridge = StateBridgeGo.emit(p, "example/lending")
        assert(bridge.contains(""".Value("id", "?", row.ID)"""))
        assertEquals(bridge.contains("cannot persist zero auto-increment id"), db == "mysql")
        assertEquals(bridge.contains("\"fmt\""), db == "mysql")

  test("a non-state requirement gets an input-specific skip reason"):
    val example = """service Example {
      |  operation Deposit {
      |    input: amount: Int
      |    requires: amount > 0
      |    ensures: true
      |  }
      |}""".stripMargin
    SynthFixture.fromSource(example).map: p =>
      List(GoBehavioral.emitFor(p), TsBehavioral.emitFor(p)).foreach: out =>
        assert(out.skips.exists(s =>
          s.kind == "requires[0]" && s.reason.contains("negative input")
        ))

  private def service(faulty: Boolean): Resource[IO, String] =
    val held = new AtomicBoolean(false)
    val bind = IO.blocking(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0))
    Resource.make(bind)(server => IO.blocking(server.stop(0))).evalMap: server =>
      IO.blocking:
        val _ = server.createContext(
          "/",
          exchange =>
            try
              val _ = exchange.getRequestBody.readAllBytes()
              val (code, body) = exchange.getRequestURI.getPath match
                case "/redirect" =>
                  exchange.getResponseHeaders.add("Location", "/elsewhere")
                  (302, "")
                case "/admin/reset" =>
                  held.set(false)
                  (204, "")
                case "/admin/seed/book"   => (201, """{"id":42}""")
                case "/admin/seed/reader" => (201, """{"id":7}""")
                case "/books/42/reserve" =>
                  held.set(!faulty)
                  (200, """{"book":{"id":42,"status":"HELD"}}""")
                case "/admin/state" =>
                  val status = if held.get() then "HELD" else "READY"
                  (
                    200,
                    s"""{"books":{"42":{"id":42,"status":"$status"}},"readers":{"7":{"id":7,"active":true}}}"""
                  )
                case _ => (404, "{}")
              val bytes = body.getBytes(StandardCharsets.UTF_8)
              exchange.getResponseHeaders.add("Content-Type", "application/json")
              exchange.sendResponseHeaders(code, if code == 204 then -1L else bytes.length.toLong)
              if code != 204 then exchange.getResponseBody.write(bytes)
            finally exchange.close()
        )
        server.start()
        s"http://127.0.0.1:${server.getAddress.getPort}"

  private def probe(dir: Path, target: String, faulty: Boolean): IO[Unit] =
    service(faulty).use: url =>
      IO.blocking:
        val transition = "reserve_transition_ready_to_held"
        val selected   = s"$transition|redirect_response"
        val command = if target == "go-chi" then
          List(
            "go",
            "test",
            "-buildvcs=false",
            "-tags",
            "conformance",
            "-count=1",
            "-run",
            selected,
            "./tests"
          )
        else List(dir.getParent.resolve("node_modules/.bin/vitest").toString, "run", "-t", selected)
        val log = dir.resolve("runner.log")
        val proc = new ProcessBuilder(command*).directory(dir.toFile).redirectErrorStream(true)
          .redirectOutput(log.toFile)
        val _       = proc.environment().put("VOWFOX_TEST_BASE_URL", url)
        val _       = proc.environment().put("VOWFOX_TEST_PROFILE", "smoke")
        val events  = Files.createTempFile(dir, "sample", ".events")
        val _       = proc.environment().put("VOWFOX_COVERAGE_EVENTS", events.toString)
        val process = proc.start()
        try
          assert(process.waitFor(75, TimeUnit.SECONDS), "native conformance runner timed out")
          val text    = Files.readString(log)
          val outcome = if faulty then "failed" else "executed"
          assert(Files.readString(events).contains(s"$transition\t$outcome\n"), text)
          if faulty then
            assert(process.exitValue() != 0, text)
            assert(text.contains("transition[READY_to_HELD]"), text)
          else assertEquals(process.exitValue(), 0, text)
        finally
          if process.isAlive then
            val _ = process.destroyForcibly()

  // Native CI jobs supply an existing module with dependencies already installed.
  List("go-chi" -> "VOWFOX_GO_TEST_ROOT", "ts-express" -> "VOWFOX_TS_TEST_ROOT").foreach:
    (target, key) =>
      sys.env.get(key).foreach: root =>
        test(s"$target detects a successful reply that leaves the book in READY"):
          val create = IO.blocking(Files.createTempDirectory(Path.of(root).toAbsolutePath, "probe"))
          Resource.make(create)(dir =>
            IO.blocking:
              Using.resource(Files.walk(dir))(
                _.iterator.asScala.toList.reverse.foreach(Files.delete)
              )
          ).use: dir =>
            for
              p <- profile(target)
              _ <- IO.blocking:
                     TestEmit.emit(p).foreach: f =>
                       val path = dir.resolve(f.path)
                       val _    = Files.createDirectories(path.getParent)
                       val _    = Files.writeString(path, f.content)
                     if target == "go-chi" then
                       val _ = Files.writeString(
                         dir.resolve("tests/redirect_test.go"),
                         """package tests
                           |import "testing"
                           |func Test_redirect_response(t *testing.T) {
                           |  if client.get("/redirect").Status() != 302 { t.Fatal("redirect followed") }
                           |}
                           |""".stripMargin
                       )
                     else
                       val _ = Files.writeString(
                         dir.resolve("tests/redirect.test.ts"),
                         """import { expect, test } from "vitest";
                           |import { client } from "./_client";
                           |test("redirect_response", async () => {
                           |  expect((await client.get("/redirect")).status).toBe(302);
                           |});
                           |""".stripMargin
                       )
              _ <- probe(dir, target, false)
              _ <- probe(dir, target, true)
            yield ()
