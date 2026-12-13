package vowfox.testgen

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.ir.TransitionContracts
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
