package vowfox.testgen

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.parser.Builder
import vowfox.parser.Parse
import vowfox.profile.Annotate

import scala.util.Using

class TestEmitTest extends CatsEffectSuite:

  private def loadProfiledFor(path: String, target: String) =
    val src = Using.resource(scala.io.Source.fromFile(path))(_.getLines.mkString("\n"))
    Parse.parseSpec(src).flatMap:
      case Right(parsed) =>
        Builder.buildIR(parsed.tree).map:
          case Right(ir) => SynthFixture.asSynthesized(Annotate.buildProfiledService(ir, target))
          case Left(err) => fail(s"build error: $err")
      case Left(err) => fail(s"parse error: $err")

  private def loadProfiled(path: String) =
    loadProfiledFor(path, "python-fastapi-postgres")

  test("TestEmit output is byte-identical across every fastapi dialect"):
    for
      pg <- loadProfiledFor("fixtures/spec/url_shortener.spec", "python-fastapi-postgres")
      sl <- loadProfiledFor("fixtures/spec/url_shortener.spec", "python-fastapi-sqlite")
      my <- loadProfiledFor("fixtures/spec/url_shortener.spec", "python-fastapi-mysql")
    yield
      val ref = TestEmit.emit(pg).map(f => f.path -> f.content).toMap
      assertEquals(
        TestEmit.emit(sl).map(f => f.path -> f.content).toMap,
        ref,
        "sqlite testgen output diverges from postgres"
      )
      assertEquals(
        TestEmit.emit(my).map(f => f.path -> f.content).toMap,
        ref,
        "mysql testgen output diverges from postgres"
      )

  test("emit produces 12 files at the locked paths"):
    loadProfiled("fixtures/spec/url_shortener.spec").map: profiled =>
      val files = TestEmit.emit(profiled)
      val paths = files.map(_.path).toSet
      assertEquals(
        paths,
        Set(
          "tests/__init__.py",
          "tests/conftest.py",
          "tests/predicates.py",
          "tests/redaction.py",
          "tests/strategies.py",
          "tests/strategies_user.py",
          "tests/test_behavioral_url_shortener.py",
          "tests/test_stateful_url_shortener.py",
          "tests/test_structural_url_shortener.py",
          "tests/run_conformance.py",
          "tests/_testgen_skips.json",
          "pytest.ini"
        )
      )

  test("strategies.py imports predicates and defines one strategy per type-alias/enum"):
    loadProfiled("fixtures/spec/url_shortener.spec").map: profiled =>
      val files      = TestEmit.emit(profiled)
      val strategies = files.find(_.path == "tests/strategies.py").get.content
      assert(strategies.contains("from tests.predicates import is_valid_email, is_valid_uri"))
      assert(strategies.contains("def strategy_short_code():"))
      assert(strategies.contains("def strategy_long_url():"))
      assert(strategies.contains("def strategy_base_url():"))

  test("behavioral test file imports the strategies and conftest client"):
    loadProfiled("fixtures/spec/url_shortener.spec").map: profiled =>
      val files = TestEmit.emit(profiled)
      val beh   = files.find(_.path == "tests/test_behavioral_url_shortener.py").get.content
      assert(beh.contains("from tests.conftest import client"))
      assert(beh.contains("from tests.strategies import"))
      assert(beh.contains("strategy_short_code"))
      assert(beh.contains("def test_shorten_ensures_"), s"no shorten ensures test:\n$beh")

  test("safe_counter behavioral emits Increment against the backed scalar (#407)"):
    loadProfiled("fixtures/spec/safe_counter.spec").map: profiled =>
      val files = TestEmit.emit(profiled)
      val beh   = files.find(_.path == "tests/test_behavioral_safe_counter.py").get.content
      assert(
        beh.contains("def test_increment_ensures_0("),
        s"Increment.ensures must emit against the backed scalar `count`:\n$beh"
      )
      val skips = files.find(_.path == "tests/_testgen_skips.json").get.content
      assert(
        !skips.contains("not backed by an entity table"),
        s"no unbacked-state skips expected in the manifest:\n$skips"
      )

  test("_testgen_skips.json is well-formed and contains no ExprToPython coverage skips"):
    loadProfiled("fixtures/spec/url_shortener.spec").map: profiled =>
      val files = TestEmit.emit(profiled)
      val skips = files.find(_.path == "tests/_testgen_skips.json").get.content
      assert(skips.startsWith("{"))
      assert(skips.contains("\"service\": \"UrlShortener\""))
      assert(skips.contains("\"behavioral_skipped\""))
      assert(skips.contains("\"structural_skipped\""))
      assert(
        !skips.contains("MapLiteral") && !skips.contains("SetComprehension") &&
          !skips.contains("With (record update)") && !skips.contains("Constructor("),
        s"ExprToPython coverage skips reappeared:\n$skips"
      )
      val parsed = io.circe.parser.parse(skips)
      assert(parsed.isRight, s"not valid JSON: ${parsed.left.toOption}")

  test("testgen no longer emits the admin router (codegen owns it)"):
    loadProfiled("fixtures/spec/url_shortener.spec").map: profiled =>
      val files = TestEmit.emit(profiled)
      assert(!files.exists(_.path.startsWith("app/routers/")), "admin router is codegen's")

  test("conftest, predicates, pytest.ini, run_conformance are byte-identical to bundled templates"):
    loadProfiled("fixtures/spec/safe_counter.spec").map: profiled =>
      val files = TestEmit.emit(profiled)
      assertEquals(files.find(_.path == "tests/conftest.py").get.content, Templates.conftest)
      assertEquals(
        files.find(_.path == "tests/predicates.py").get.content,
        Templates.predicates(profiled.ir)
      )
      assertEquals(files.find(_.path == "pytest.ini").get.content, Templates.pytestIni)
      assertEquals(
        files.find(_.path == "tests/run_conformance.py").get.content,
        Templates.runConformance
      )

  test("auth-protected operations are honest-skipped on python (runtime enforces; #26)"):
    loadProfiled("fixtures/spec/auth_service.spec").map: profiled =>
      val files = TestEmit.emit(profiled)
      val skips = files.find(_.path == "tests/_testgen_skips.json").get.content
      assert(skips.contains("protected by requires_auth"), skips)
      assert(skips.contains("Logout"), skips)
      assert(skips.contains("RefreshToken"), skips)
      val behavioral = files.find(_.path == "tests/test_behavioral_auth_service.py").get.content
      assert(!behavioral.contains("def test_logout_"), "no behavioral tests for protected ops")

  test("run_conformance.py orchestrates all three phases with JUnit XML"):
    loadProfiled("fixtures/spec/safe_counter.spec").map: profiled =>
      val files  = TestEmit.emit(profiled)
      val runner = files.find(_.path == "tests/run_conformance.py").get.content
      assert(runner.contains("tests/test_structural_*.py"))
      assert(runner.contains("tests/test_behavioral_*.py"))
      assert(runner.contains("tests/test_stateful_*.py"))
      assert(runner.contains("--junitxml="))
      assert(runner.contains("VOWFOX_TEST_PROFILE"))
      assert(runner.contains("/admin/reset"))

  test("run_conformance.py distinguishes infra failures (exit 2) from test failures (exit 1)"):
    loadProfiled("fixtures/spec/safe_counter.spec").map: profiled =>
      val files  = TestEmit.emit(profiled)
      val runner = files.find(_.path == "tests/run_conformance.py").get.content
      assert(runner.contains("class Outcome"))
      assert(runner.contains("INFRA"))
      assert(runner.contains("return 2"))
      assert(runner.contains("return 1"))
      assert(runner.contains("return 0"))

  test("safe_counter has no strategies (no type aliases or enums)"):
    loadProfiled("fixtures/spec/safe_counter.spec").map: profiled =>
      val files      = TestEmit.emit(profiled)
      val strategies = files.find(_.path == "tests/strategies.py").get.content
      assert(strategies.contains("# No strategies generated"))
      val beh = files.find(_.path == "tests/test_behavioral_safe_counter.py").get.content
      assert(
        !beh.contains("from tests.strategies import"),
        "no strategies, so no import line should appear"
      )

  test("skip reports round-trip control characters and preserve every reason"):
    val special  = "quotes \" and \\ controls \b\f\n\r\t" + 1.toChar + " café"
    val strategy = StrategySpec("Id", "id", "", List("first", special))
    val reason   = TestSkip("Get", "postcondition", special)
    val raw      = TestEmit.renderSkipsJson("Library", List(strategy), List(reason), Nil)
    IO:
      val doc = io.circe.parser.parse(raw).fold(throw _, identity).hcursor
      assertEquals(doc.get[Int]("version").toOption, Some(1))
      val strategies = doc.downField("strategies_skipped").downArray
      assertEquals(strategies.get[String]("reason").toOption, Some("first"))
      assertEquals(strategies.right.get[String]("reason").toOption, Some(special))
      val skip = doc.downField("behavioral_skipped").downArray
      assertEquals(skip.get[String]("reason").toOption, Some(special))
      assertEquals(skip.get[String]("operation").toOption, Some("Get"))
      assertEquals(skip.get[String]("kind").toOption, Some("postcondition"))
      assertEquals(doc.downField("structural_skipped").values.map(_.size), Some(0))
