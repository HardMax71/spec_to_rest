package vowfox.testgen

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.ir.TransitionContracts
import vowfox.ir.generated.VowfoxGenerated.operName
import vowfox.ir.generated.VowfoxGenerated.svcOperations
import vowfox.parser.testutil.SpecFixtures
import vowfox.profile.ProfiledService

import java.nio.file.Files
import java.nio.file.Paths

class StateSeedTest extends CatsEffectSuite:
  private def lending: IO[ProfiledService] =
    SpecFixtures.loadIR("lending", "runtime").map: source =>
      val lowered = TransitionContracts.lower(source).fold(e => fail(e.message), identity)
      SynthFixture.profiled(lowered)

  test("a lookup uses the returned key and checks membership before making the request"):
    lending.map: profile =>
      val out = Behavioral.emitFor(profile)
      val test =
        out.tests.find(_.name == "test_lookup_ensures_0").getOrElse(fail(out.skips.toString))
      val body  = test.body
      val seed  = body.indexOf("""book_id = seed.json()["id"]""")
      val check = body.indexOf("""pre_state["books"]""")
      assert(seed > 0 && seed < check && check < body.indexOf("response = client.get("), body)
      assert(!body.contains("assume(response.status_code"), body)
      assert(body.contains("""((response_data) == (pre_state["books"][book_id]))"""), body)

  test("guarded tests seed both rows and isolate a different rejected conjunct each time"):
    lending.map: profile =>
      val out   = Behavioral.emitFor(profile)
      val cases = out.tests.filter(_.name.startsWith("test_reserve_transition_ready_"))
      assertEquals(cases.size, 3, out.skips.toString)
      assert(
        !out.skips.exists(s => s.operation == "Reserve" && s.kind.startsWith("requires")),
        out.skips.toString
      )
      assert(out.tests.exists(_.name == "test_reserve_ensures_0"))
      cases.foreach: t =>
        assert(t.body.contains("/admin/seed/book") && t.body.contains("/admin/seed/reader"), t.body)
        assert(t.body.contains("permitted(approved)"), t.body)
        assert(t.body.contains("""pre_state["readers"][reader_id]["active"]"""), t.body)
        if t.name.contains("rejected_guard") then
          assert(t.body.contains("assert post_state == pre_state"), t.body)
          assert(t.body.contains("response.status_code == 409"), t.body)
        else
          assert(
            t.body.contains("""assert post_state["books"][book_id]["status"] == "HELD""""),
            t.body
          )
      assert(cases.exists(_.body.contains("approved = False")))
      assert(cases.exists(_.body.contains("""row["active"] = False""")))

  test("two input keys can require different values in the same relation"):
    val source = """service Library {
                     entity Reader { id: Int active: Bool }
                     state { readers: Int -> lone Reader }
                     operation Compare {
                       input: a: Int, b: Int
                       output: result: Bool
                       requires: a in readers and b in readers and readers[a].active and not readers[b].active
                       ensures: result = readers[a].active
                     }
                   }"""
    SynthFixture.fromSource(source).map: profile =>
      val out = Behavioral.emitFor(profile)
      val test =
        out.tests.find(_.name == "test_compare_ensures_0").getOrElse(fail(out.skips.toString))
      assert(test.body.contains("""assume(row["id"] != a)"""), test.body)
      assert(test.body.contains("""row["active"] = True"""))
      assert(test.body.contains("""row["active"] = False"""))

  test("enum exclusions intersect before choosing the fixture value"):
    IO.blocking(Files.readString(Paths.get("fixtures/runtime/lending.spec"))).flatMap: source =>
      val spec = source.replace("READY, HELD", "READY, HELD, LOST").replace(
        "requires: book_id in books",
        "requires: book_id in books and books[book_id].status != HELD and books[book_id].status != READY"
      )
      SpecFixtures.buildFromSource("enum exclusions", spec).map: ir =>
        val lookup = svcOperations(ir).find(o => operName(o) == "Lookup").getOrElse(fail("lookup"))
        val plan   = SeedPlan.derive(lookup, ir).fold(reason => fail(reason), identity)
        val field  = SeedPlan.Slot.Field("books", "book_id", "status")
        assertEquals(plan.assignments.get(field).map(TestFormat.prettyOneLine), Some("LOST"))

  test("a predicate named client cannot replace the HTTP client, including in a rejection"):
    IO.blocking(Files.readString(Paths.get("fixtures/runtime/lending.spec"))).flatMap: src =>
      SynthFixture.fromSource(src
        .replace("permitted(flag: Bool) = flag = true", "client(flag: Bool) = true and flag = true")
        .replace("permitted(approved)", "client(approved)"))
    .map: profile =>
      val tests = Behavioral.emitFor(profile).tests
      val rejection =
        tests.find(_.body.contains("approved = False")).getOrElse(fail(tests.map(_.name).toString))
      assert(rejection.body.contains("_vowfox_predicates.client(approved)"))
      assert(rejection.body.contains("response = client.post("))

  List(
    "books[book_id].status = READY and books[book_id].status = HELD" -> "infeasible",
    "books[book_id].id > 100"                                        -> "unsupported"
  ).foreach: (extra, reason) =>
    test(s"$reason precondition reports the affected postconditions"):
      IO.blocking(Files.readString(Paths.get("fixtures/runtime/lending.spec")))
        .flatMap(src =>
          SynthFixture.fromSource(src.replace(
            "requires: book_id in books",
            s"requires: book_id in books and $extra"
          ))
        )
        .map: profile =>
          val out   = Behavioral.emitFor(profile)
          val skips = out.skips.filter(s => s.operation == "Lookup" && s.kind.startsWith("ensures"))
          assertEquals(skips.map(_.kind), List("ensures[0]", "ensures[1]", "ensures[2]"))
          assert(skips.forall(_.reason.startsWith(reason)), skips.toString)
          assert(!out.tests.exists(_.name.startsWith("test_lookup_ensures")))
