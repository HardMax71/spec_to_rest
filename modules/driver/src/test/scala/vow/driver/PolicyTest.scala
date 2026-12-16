package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Compare
import vow.Inspect
import vow.Migration
import vow.Verify
import vow.syntax.Format
import vow.syntax.Parser

class PolicyTest extends CatsEffectSuite:
  private val fixture = "modules/driver/src/test/resources/classify.vow"

  private def check(source: String): Verify.Checked =
    Samples.check(source).fold(errors => fail(errors.mkString(", ")), identity)

  List(
    ("added input", "Decline | Refer", "Decline | Refer | Delay", "V141", "Delay"),
    ("partial nested match", "Desk | Service", "Desk | Service | Partner", "V141", "Partner"),
    ("partial result match", "Close | Consult", "Close | Consult | Hold", "V141", "Hold"),
    ("unknown label", "Accept | Decline ->", "Accept | Legacy ->", "V116", "Legacy"),
    ("duplicate label", "Accept | Decline ->", "Accept | Accept | Decline ->", "V101", "Accept"),
    ("unknown result", "Desk -> Consult", "Desk -> Accept", "V116", "Accept"),
    (
      "key parameter",
      "reply: Reply, origin: Source) ->",
      "reply: Ticket, origin: Source) ->",
      "V140",
      "Ticket"
    ),
    ("unknown variable", "match reply", "match other", "V142", "other"),
    (
      "unused parameter",
      "origin: Source) -> Result",
      "origin: Source, extra: Reply) -> Result",
      "V142",
      "extra"
    ),
    ("repeated match", "match origin", "match reply", "V142", "reply"),
    ("wrong argument order", "classify(reply, origin)", "classify(origin, reply)", "V110", "Reply"),
    ("wrong argument count", "classify(reply, origin)", "classify(reply)", "V143", "2 arguments"),
    ("unknown policy", "classify(reply, origin)", "decide(reply, origin)", "V143", "decide"),
    ("missing field", "classify(reply, origin)", "classify(other, origin)", "V113", "other"),
    ("fixed write", "Close -> Closed", "Close -> Closed(ticket)", "V146", "fixed"),
    (
      "fixed declaration",
      "state Waiting(origin",
      "state Waiting(ticket: Ticket, origin",
      "V101",
      "ticket"
    ),
    (
      "opening alias",
      "start Office.Open(ticket,",
      "start Office.Open(ticket as id,",
      "V144",
      "ticket"
    ),
    (
      "fixed shadow",
      "on Reviewer.Send(reply)",
      "on Reviewer.Send(reply as ticket)",
      "V101",
      "ticket"
    ),
    ("wrong state", "in Consultation | Closed", "in Waiting(origin) | Closed", "V147", "fields"),
    (
      "unknown correlation",
      "matching ticket, origin",
      "matching ticket, unknown",
      "V148",
      "unknown"
    ),
    ("unknown sample", "ticket = other", "ticket = typo", "V151", "typo"),
    (
      "sample mismatch",
      "origin = Desk) -> Waiting",
      "origin = ticket) -> Waiting",
      "V152",
      "Ticket"
    ),
    ("mixed keys", "ticket = other", "ticket = \"A\"", "V153", "Ticket"),
    ("sample declaration", "other: Ticket", "other: Reply", "V150", "key type"),
    (
      "overlap",
      "in Waiting(origin) {",
      "in Waiting(origin) { on Reviewer.Send(ticket as id, reply, origin as who) -> Closed",
      "V212",
      "handler"
    ),
    ("uncovered alternative", "else -> reject Final\n    }", "\n    }", "V213", "Reviewer.Send")
  ).foreach: (label, before, after, code, detail) =>
    test(s"reject $label with a source location"):
      Samples.read(fixture).map: text =>
        assert(text.contains(before))
        val modified = text.replace(before, after)
        val issues   = Samples.check(modified).swap.getOrElse(fail("accepted invalid decision"))
        assert(
          issues.exists(p =>
            p.code == code && p.at.line > 0 && (p.message + p.hint).contains(detail)
          ),
          issues
        )

  test("a journal may change its total even when the ordinary handlers preserve it"):
    Samples.read("examples/startups/Compute.vow").map: source =>
      val text = source.replace("fixed lease: Lease", "fixed lease: Lease\n  fixed quota: Minutes")
        .replace("quota: Minutes, left: Minutes", "left: Minutes")
        .replace("(quota, left", "(left")
      val errors = Samples.plan(text).swap.getOrElse(fail("froze an adjustable quota"))
      assert(errors.exists(p => p.code == "V145" && p.message.contains("quota")), errors)

  test("fixed fields remain in the public state and policy calls stay named in explanations"):
    for
      source <- Samples.read(fixture)
      result <- Main.execute(List("run", fixture, "--explain"))
    yield
      val plan = check(source).plan
      assert(plan.schema.states.forall(_.fields.head.name == "ticket"))
      val detail = Inspect(plan)
      assert(detail.contains("policy classify(reply: Reply, origin: Source) -> Result"), detail)
      assert(detail.contains("Accept or Decline | any"), detail)
      assert(
        detail.linesIterator.exists(row => row.contains("Desk") && row.endsWith("Consult")),
        detail
      )
      assert(detail.contains("fixed ticket: Ticket"))
      assertEquals(result.status, 0)
      assert(result.text.contains("classify(event.reply, state.origin) == Consult"), result)
      assert(result.text.contains("Office.Open(ticket, origin=Desk)"), result)
      assert(!result.text.contains("ticket=ticket"), result)
      assert(result.text.contains("reject Unrelated"), result)

  test("formatting keeps policy calls compact, splits guards and preserves comments"):
    Samples.read(fixture).map: source =>
      val oneLine =
        source.replace("Refer\n      and", "Refer and").replace("classify(", "classify (")
      val text =
        Format(oneLine + "// Retain this.\n").fold(errors => fail(errors.toString), identity)
      assert(text.contains("match classify(reply, origin)"), text)
      assert(text.contains("when reply == Refer\n      and origin == Service"), text)
      assert(text.endsWith("// Retain this."))
      assertEquals(Format(text), Right(text))
      assertEquals(check(text).examined, check(source).examined)

  test("deeply nested matches produce a diagnostic before recursive parsing"):
    Samples.read(fixture).map: text =>
      val nested = "match origin { Desk -> " * 1024 + "Consult" + " }" * 1024
      val issues = Parser.parse(text.replace("Desk -> Consult", "Desk -> " + nested)).left.toOption
      assertEquals(issues.toList.flatten.map(_.code), List("V154"))

  private def withExactTickets(text: String, first: String, second: String): String =
    val (process, scenarios) = text.splitAt(text.indexOf("\nexpect "))
    val concrete = scenarios.linesIterator.filterNot(_.trim.startsWith("given ")).mkString("\n")
      .replace("ticket = other", s"ticket = $second")
      .replace("(ticket,", s"(ticket = $first,")
      .replace("(ticket)", s"(ticket = $first)")
    process + concrete

  test("renaming a sample preserves its identity but changing an exact key requires review"):
    Samples.read(fixture).map: text =>
      def changes(from: String, to: String): List[String] =
        Compare(check(from), check(to), Verify.DefaultBudget).fold(p => fail(p.message), _.changes)
      val renamed =
        text.replace("other: Ticket", "unrelated: Ticket").replace("= other,", "= unrelated,")
      assertEquals(changes(text, renamed), Nil)
      val exact  = withExactTickets(text, "@A", "\"other-1\"")
      val quoted = exact.replace("@A", "\"@A\"")
      assertEquals(changes(exact, quoted), Nil)
      assert(changes(quoted, exact.replace("@A", "\"A\"")).exists(_.contains("RouteReferral")))

  private def retry: String =
    """edition 1
    |module Test.Office version 1
    |key Ticket
    |source Desk = Open(ticket: Ticket) | Fail | Expire | Retry
    |sink Work = Ask(ticket: Ticket)
    |process Office by Ticket {
    |  fixed ticket: Ticket
    |  state Running | Failed
    |  start Desk.Open(ticket) -> Running
    |  in Running {
    |    on Desk.Fail -> Failed
    |    on Desk.Expire -> Failed
    |  }
    |  in Failed {
    |    on Desk.Retry -> Failed emit Work.Ask(ticket)
    |  }
    |  otherwise reject Stale
    |}
    |expect Recover {
    |  given ticket: Ticket
    |  Desk.Open(ticket) -> Running(ticket)
    |  Desk.Fail -> Failed(ticket)
    |  Desk.Fail -> reject Stale
    |  Desk.Retry -> Failed(ticket) emit Work.Ask(ticket)
    |}
    |expect Stop {
    |  given other: Ticket
    |  Desk.Open(ticket = other) -> Running(ticket = other)
    |  Desk.Expire -> Failed(ticket = other)
    |  Desk.Retry -> Failed(ticket = other)
    |}""".stripMargin

  test("the same observed inputs cannot require different work after different histories"):
    IO:
      val errors  = Samples.check(retry).swap.getOrElse(fail("accepted contradictory answers"))
      val problem = errors.find(_.code == "V214").getOrElse(fail(errors.toString))
      List("Recover step 4", "Stop step 3", "Desk.Retry", "Work.Ask", "Failed").foreach: part =>
        assert(problem.hint.contains(part), problem)

  test("different exact identities remain distinct in conflicting example diagnostics"):
    IO:
      val exact  = withExactTickets(retry, "\"one\"", "\"two\"")
      val issues = Samples.check(exact).swap.getOrElse(fail("missed the incorrect answer"))
      assertEquals(issues.map(_.code), List("V208"))
      val same = Samples.check(exact.replace("\"two\"", "\"one\""))
      assert(same.left.exists(_.exists(_.code == "V214")), same)

  test("a state migration must preserve its fixed field even when both fields have the same type"):
    IO:
      val before = """edition 1
        |module Test.Office version 1
        |key Ticket
        |source Desk = Open(ticket: Ticket, other: Ticket)
        |process Office by Ticket {
        |  fixed ticket: Ticket
        |  state Active(other: Ticket)
        |  start Desk.Open(ticket, other) -> Active(other)
        |  otherwise reject Stale
        |}""".stripMargin
      val after = before.replace("version 1", "version 2")
      val mapping = Parser.migration("""edition 1 module Test.Office version 1 -> 2 process Office {
        |  state Active(ticket, other) -> Active(ticket = other, other = ticket)
        |}""".stripMargin)
      val result =
        mapping.flatMap(Migration.check(check(before), check(after), _, Verify.DefaultBudget))
      assert(result.left.exists(_.exists(_.code == "V311")), result)

  private def checkReview(before: String, revised: String, expected: String*): Unit =
    val previous = check(before)
    val next     = check(revised.replace("version 1", "version 2"))
    val plan     = previous.plan
    val mapping = Parser.migration(
      s"edition 1 module ${plan.module.text} version 1 -> 2 process ${plan.process} {}"
    )
    val result = mapping.flatMap(Migration.check(previous, next, _, Verify.DefaultBudget))
      .fold(errors => fail(errors.toString), identity)
    val report = result.report.render
    assert(!result.report.broken, report)
    assert(result.converter.nonEmpty)
    assert(report.startsWith("REVIEW"), report)
    expected.foreach(part => assert(report.contains(part), report))

  test("the previous version can be preserved while a new reply inherits an answer"):
    IO:
      val before = """edition 1
        |module Test.Office version 1
        |key Ticket
        |type Reply = Accept | Decline
        |source Desk = Open | Send(reply: Reply)
        |process Office by Ticket {
        |  state Waiting | Closed
        |  start Desk.Open -> Waiting
        |  in Waiting {
        |    on Desk.Send(reply) when reply != Decline -> Closed
        |  }
        |  otherwise reject Stale
        |}""".stripMargin
      checkReview(
        before,
        before.replace("Accept | Decline", "Accept | Decline | Delay"),
        "No explicit case for Delay.",
        "Desk.Send(reply=Delay)",
        "1. Desk.Open"
      )

  test("a policy change report distinguishes an inspected value from an untested alternative"):
    Samples.read(fixture).map: before =>
      val revised = before.replace("Desk | Service", "Desk | Service | Partner")
        .replace("Service -> Close", "Service | Partner -> Close")
      checkReview(
        before,
        revised,
        "Explicit answer for Partner in state.origin.",
        "No explicit case for Partner in event.origin.",
        "No explicit case for Partner.",
        "Office.Open(ticket="
      )
