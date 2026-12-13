package vowfox.testgen

import io.circe.Json
import io.circe.parser.parse
import munit.CatsEffectSuite
import vowfox.ir.generated.VowfoxGenerated.operEnsures
import vowfox.ir.generated.VowfoxGenerated.operName
import vowfox.ir.generated.VowfoxGenerated.svcOperations
import vowfox.parser.testutil.SpecFixtures
import vowfox.profile.ProfiledService

class ClauseManifestTest extends CatsEffectSuite:
  private def entries(p: ProfiledService): Map[String, Json] =
    val file = TestEmit.emit(p).find(_.path == ClauseManifest.path).getOrElse(fail("manifest"))
    val doc  = parse(file.content).fold(e => fail(e.message), identity).hcursor
    assertEquals(doc.get[String]("target"), Right(p.profile.name))
    val rows = doc.get[List[Json]]("clauses").fold(e => fail(e.message), identity)
    val map =
      rows.map(r => r.hcursor.get[String]("id").fold(e => fail(e.message), identity) -> r).toMap
    assertEquals(map.size, rows.size)
    map

  test("unimplemented operations retain each omitted postcondition and its location"):
    SynthFixture.raw("url_shortener").map: p =>
      val out = entries(p)
      val shorten =
        svcOperations(p.ir).find(o => operName(o) == "Shorten").getOrElse(fail("Shorten"))
      val clauses = operEnsures(shorten).indices.toList.map(i => s"Shorten.ensures[$i]")
      assert(clauses.nonEmpty)
      ("Shorten.call" :: clauses).foreach: id =>
        val row = out(id).hcursor
        assertEquals(row.get[String]("generation"), Right("unsupported"))
        assert(row.get[String]("reason").exists(_.contains("stub")))
        assert(row.downField("source").get[Int]("line").exists(_ > 0))

  test("untranslatable invariants are attributed to the specific operation"):
    SynthFixture.load("safe_counter").map: p =>
      val bad = p.ir.copy(i = SynthFixture.invalidInvariant.i)
      val row = entries(p.copy(ir = bad))("Increment.invariant[badInv]").hcursor
      assertEquals(row.get[String]("generation"), Right("unsupported"))
      assert(row.get[String]("reason").exists(_.contains("nonsense")), row.toString)

  test("each target links guard checks, postconditions and transitions to test names"):
    SpecFixtures.loadIR("lending", "runtime").map: ir =>
      for target <- List("go-chi-sqlite", "python-fastapi-sqlite", "ts-express-sqlite") do
        val out = entries(SynthFixture.profiled(ir, target))
        List("requires[3]", "requires[4]", "ensures[1]", "transition[READY_to_HELD]").foreach: k =>
          val row = out("Reserve." + k).hcursor
          assert(row.get[List[String]]("tests").exists(_.nonEmpty), s"$target $k: $row")
          assert(row.downField("source").get[Int]("line").exists(_ > 0))
