package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Compare
import vow.Migration
import vow.Problem
import vow.Scenario
import vow.Verify
import vow.syntax.Parser

import java.nio.file.Files

class CommitmentTest extends CatsEffectSuite:
  private val process = """edition 1 module Test.Duties version 1
    |key Job
    |type Count = Int[1..7]
    |source Desk = Start(left: Count, right: Count) | Confirm | Retry
    |source Log = Done(left: Count, right: Count)
    |process Task by Job {
    |  state Draft(left: Count, right: Count) | Open(left: Count, right: Count) | Closed
    |  start Desk.Start(left, right) -> Draft(left, right)
    |  in Draft(left, right) {
    |    on Desk.Confirm -> Open(left, right)
    |  }
    |  in Open(left, right) {
    |    on Desk.Retry -> Open(left, right)
    |    on Log.Done(left as a, right as b) when left == a and right == b
    |      -> Closed else -> reject Mismatch
    |  }
    |  otherwise reject Invalid
    |}""".stripMargin
  private val declaration = """
    |commitment Complete {
    |  issue in Draft on Desk.Confirm
    |  keep left, right
    |  pending Open
    |  settle on Log.Done
    |}""".stripMargin
  private val original = process + declaration
  private val updated  = original.replace("version 1", "version 2")
  private val mapping  = "edition 1 module Test.Duties version 1 -> 2 process Task"

  private def accept[A](result: Either[List[Problem], A]): A =
    result.fold(errors => fail(errors.mkString(", ")), identity)

  private def checked(input: String): Verify.Checked =
    accept(Samples.check(input))

  private def migrate(candidate: String, rules: String = ""): Migration.Result =
    val spec = accept(Parser.migration(s"$mapping { $rules }"))
    accept(Migration.check(checked(original), checked(candidate), spec, Verify.DefaultBudget))

  List(
    ("unknown issue event", "on Desk.Confirm\n", "on Desk.Missing\n", "V106", "Desk.Missing"),
    ("unknown pending state", "pending Open", "pending Lost", "V106", "Lost"),
    ("unknown receipt", "settle on Log.Done", "settle on Missing.Done", "V106", "Missing.Done"),
    ("same receipt and trigger", "settle on Log.Done", "settle on Desk.Confirm", "V127", "receipt"),
    ("issue while pending", "pending Open", "pending Open | Draft", "V127", "pending"),
    ("duplicate term", "keep left, right", "keep left, left", "V101", "left"),
    ("duplicate state", "pending Open", "pending Open | Open", "V101", "Open"),
    ("absent source term", "keep left, right", "keep other", "V128", "other"),
    ("ambiguous term", "| Confirm |", "| Confirm(left: Count) |", "V128", "Ambiguous"),
    (
      "receipt loses a term",
      "Log = Done(left: Count, right: Count)",
      "Log = Done(left: Count)",
      "V128",
      "right"
    ),
    (
      "wrong domain",
      "Open(left: Count, right: Count)",
      "Open(left: Job, right: Count)",
      "V128",
      "left"
    ),
    (
      "issue rejected",
      "Desk.Confirm -> Open(left, right)",
      "Desk.Confirm -> reject No",
      "V210",
      "Must open"
    ),
    (
      "missed issue",
      "Desk.Confirm -> Open(left, right)",
      "Desk.Confirm -> Closed",
      "V210",
      "Complete"
    ),
    (
      "fabricated duty",
      "-> Draft(left, right)",
      "-> Open(left, right)",
      "V210",
      "without its issue"
    ),
    ("silent loss", "Retry -> Open(left, right)", "Retry -> Closed", "V210", "Keep Complete"),
    (
      "silent change",
      "Retry -> Open(left, right)",
      "Retry -> Open(left = right, right)",
      "V210",
      "unchanged"
    ),
    (
      "second issue",
      "on Desk.Retry",
      "on Desk.Confirm -> Open(left, right) on Desk.Retry",
      "V210",
      "outside"
    ),
    ("unmatched receipt", "reject Mismatch", "Closed", "V210", "Reject this receipt"),
    (
      "wrong receipt after closure",
      "otherwise reject",
      "in Closed { on Log.Done(left, right) -> Closed } otherwise reject",
      "V210",
      "no open"
    ),
    ("matching receipt rejected", "-> Closed else", "-> reject Wrong else", "V210", "must settle"),
    (
      "matching receipt kept open",
      "-> Closed else",
      "-> Open(left, right) else",
      "V210",
      "must settle"
    )
  ).foreach: (name, before, after, code, message) =>
    test(name):
      IO:
        val input = original.replace(before, after)
        assertNotEquals(input, original)
        val errors = Samples.check(input).swap.getOrElse(fail(s"Accepted $name"))
        assert(
          errors.exists(p =>
            p.code == code && p.at.line > 0 &&
              (p.message + p.hint).contains(message)
          ),
          errors
        )

  test("a default rejection cannot hide a missing receipt handler in another pending state"):
    IO:
      val input = original.replace("| Closed", "| Later(left: Count, right: Count) | Closed")
        .replace("pending Open", "pending Open | Later")
        .replace("Retry -> Open", "Retry -> Later")
      val errors = Samples.check(input).swap.getOrElse(fail("Accepted a stranded duty"))
      assert(
        errors.exists(p =>
          p.code == "V210" && p.hint.contains("Later(") &&
            p.hint.contains("must settle")
        ),
        errors
      )

  test("receipt identities cannot be shared across two duties"):
    IO:
      val errors = Samples.check(original + declaration.replace("Complete", "Also"))
        .swap.getOrElse(fail("Accepted a shared receipt"))
      assert(errors.exists(p => p.code == "V101" && p.message.contains("Log.Done")), errors)

  test("rejections and retries preserve the same terms up to a matching receipt"):
    IO:
      val history = "Desk.Start(left = 1, right = 7) Desk.Confirm " +
        "Desk.Retry " * 40 + "Log.Done(left = 7, right = 1) Log.Done(left = 1, right = 7)"
      val result = accept(Scenario.run(checked(original), Some(accept(Parser.events(history))), 50))
      assertEquals(result.linesIterator.count(_.contains("pending Complete(left=1, right=7)")), 42)
      assert(result.contains("reject Mismatch") && result.endsWith("pending none"), result)

  test("budget exhaustion cannot certify an outstanding duty"):
    IO:
      val plan   = accept(Samples.plan(original))
      val result = accept(Verify(plan, 1))
      assert(!result.proved && result.unresolved.exists(_.code == "V202"))

  test(
    "losing a declaration breaks comparison and blocks a converter even for identical decisions"
  ):
    IO:
      val next = updated.replace(declaration, "")
      val report = Compare(checked(original), checked(next), Verify.DefaultBudget)
        .fold(p => fail(p.message), identity)
      assert(report.broken && report.render.contains("Commitment 'Complete' failed."), report)
      val migration = migrate(next)
      assert(migration.report.broken && migration.converter.isEmpty)

  test("a new declaration cannot silently open a duty on existing cases"):
    IO:
      val report = Compare(checked(process), checked(original), Verify.DefaultBudget)
        .fold(p => fail(p.message), identity)
      assert(report.broken && report.render.contains("Existing Open"), report)

  test("a coordinated swap of all equal-typed fields still changes what is owed"):
    IO:
      val swaps = List("state Draft", "state Open", "source Desk.Start", "source Log.Done").map:
        constructor =>
          val dest = constructor.split(" ").last
          s"$constructor(left, right) -> $dest(left = right, right = left)"
      val migration = migrate(updated, swaps.mkString(" "))
      assert(migration.report.broken && migration.converter.isEmpty)
      assert(migration.report.render.contains("Commitment 'Complete' failed."), migration.report)

  test("the previous receipt cannot be silently replaced by a different source"):
    IO:
      val next      = updated.replace("Log", "Vendor")
      val migration = migrate(next, "source Log.Done(left, right) -> Vendor.Done(left, right)")
      assert(
        migration.report.broken && migration.report.render.contains("required receipt"),
        migration.report
      )

  test("an event rename cannot substitute weaker evidence on the same port"):
    IO:
      val next   = updated.replace("Done", "Scheduled")
      val result = migrate(next, "source Log.Done(left, right) -> Log.Scheduled(left, right)")
      assert(
        result.report.broken && result.report.render.contains("required receipt"),
        result.report
      )

  test("changing a state name and field order preserves identical terms"):
    IO:
      val next = updated.replace("Open", "Waiting").replace(
        "Waiting(left: Count, right: Count)",
        "Waiting(right: Count, left: Count)"
      )
      val migration = migrate(next, "state Open(left, right) -> Waiting(right, left)")
      assert(!migration.report.broken && migration.converter.isDefined, migration.report)

  test("commitment words remain valid field names"):
    IO:
      val input = process.replace("left", "pending").replace("right", "commitment")
      assert(checked(input).proved)

  test("the CLI preserves the last checked output when a commitment fails"):
    Samples.scratch.use: folder =>
      val file   = folder.resolve("test.vow")
      val out    = folder.resolve("out")
      val output = out.resolve("TaskDecision.scala")
      val build  = List("build", file.toString, "--out", out.toString)
      for
        _       <- IO.blocking(Files.writeString(file, original))
        inspect <- Main.execute(List("inspect", file.toString))
        _       <- IO(assert(inspect.ascii.contains("commitment Complete("), inspect.ascii))
        result  <- Main.execute(build)
        _       <- IO(assertEquals(result.status, 0, result.ascii))
        saved   <- Samples.read(output.toString)
        _ <- IO.blocking(Files.writeString(
               file,
               original.replace("Retry -> Open(left, right)", "Retry -> Closed")
             ))
        refused <- Main.execute(build :+ "--experimental")
        _       <- Samples.read(output.toString).assertEquals(saved)
      yield
        assertEquals(refused.status, 1)
        assert(
          refused.ascii.contains("V210") && refused.ascii.contains("Desk.Retry"),
          refused.ascii
        )

  test("two independent commitments can be outstanding on one case"):
    Main.execute(List("run", "modules/driver/src/test/resources/commitments.vow")).map: response =>
      assertEquals(response.status, 0, response.ascii)
      val lines = response.ascii.linesIterator.filter(_.contains(" | pending ")).toList
      assertEquals(
        lines.map(_.split("pending ").last),
        List(
          "Send(id=@One), Save(id=@One)",
          "Save(id=@One)",
          "Save(id=@One)",
          "none"
        )
      )

  test("remapping the pending fields is checked independently of handler behavior"):
    IO:
      val result = migrate(updated, "state Open(left, right) -> Open(left = right, right = left)")
      assert(
        result.report.broken && result.report.render.contains("Mapping Open to Open"),
        result.report
      )

  test("terms may come from the issuing state and event in one transition"):
    IO:
      val split = original.replace(
        "Start(left: Count, right: Count) | Confirm",
        "Start(left: Count) | Confirm(right: Count)"
      ).replace("Draft(left: Count, right: Count)", "Draft(left: Count)").replace(
        "Desk.Start(left, right)",
        "Desk.Start(left)"
      )
        .replace("Draft(left, right)", "Draft(left)").replace(
          "Desk.Confirm ->",
          "Desk.Confirm(right) ->"
        )
      val spec   = accept(Parser.migration(s"$mapping {}"))
      val next   = checked(split.replace("version 1", "version 2"))
      val result = accept(Migration.check(checked(split), next, spec, Verify.DefaultBudget))
      assert(!result.report.broken && result.converter.isDefined, result.report)
