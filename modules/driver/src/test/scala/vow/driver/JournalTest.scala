package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Compare
import vow.Inspect
import vow.JournalRules
import vow.Migration
import vow.Problem
import vow.ScalaTarget
import vow.Scenario
import vow.Verify
import vow.syntax.Parser

class JournalTest extends CatsEffectSuite:
  private val printing = Samples.read("examples/printing/v1.vow")
  private val opening  = "@start at 0 Desk.Start(job = @Book, planned = 12)"
  private val receipt  = "@a at 1 Press.Count(job = @Book, left = 8)"
  private val two      = s"$opening $receipt @b at 2 Press.Count(job = @Book, left = 5)"

  private def accept[A](result: Either[List[Problem], A]): A =
    result.fold(errors => fail(errors.mkString(", ")), identity)

  private def simulate(input: String, commands: String): String =
    val trace = accept(Parser.events(s"history { $commands }"))
    accept(Scenario.run(accept(Samples.check(input)), Some(trace), 100))

  List(
    ("unknown duty", "journal Produce", "journal Other", "V132"),
    ("invalid ID type", "by EntryId", "by Copies", "V132"),
    ("non-source authority", "correct by Press", "correct by Packing", "V132"),
    ("unrepresentable single credit", "Int[1..", "Int[2..", "V132"),
    ("unknown actor", "amend by Desk to 10", "amend by Clerk to 10", "V132"),
    ("oversized revision", "@start at 0", "@start at 9223372036854775808", "V133"),
    ("zero credit", "@first by Press to 2", "@first by Press to 0", "V111"),
    ("absent assertion", "-> reject Unauthorized", "", "V115"),
    ("incorrect correction", "@first by Press to 2", "@first by Press to 3", "V208"),
    ("incorrect amendment", "amend by Desk to 10", "amend by Desk to 8", "V208"),
    ("changed reversal", "@second by Press", "@first by Press", "V208")
  ).foreach: (label, old, updated, code) =>
    test(s"locate $label"):
      printing.map: input =>
        val errors = Samples.check(input.replace(old, updated)).swap.getOrElse(fail(label))
        assert(errors.exists(p => p.code == code && p.at.line > 1), errors)

  List(
    ("@x at 3 amend by Desk to 7", "InvalidBalance"),
    ("@x at 3 amend by Desk to 12", "Unchanged"),
    ("@x at 3 amend by Press to 19", "Unauthorized"),
    ("@x at 3 correct @a by Press to 9", "InvalidBalance"),
    ("@x at 3 correct @a by Press to 4", "Unchanged"),
    ("@x at 3 reverse @start by Press", "UnknownReceipt"),
    ("@x at 3 correct @x by Press to 2", "UnknownReceipt"),
    ("@x at 3 reverse @a by Desk", "Unauthorized"),
    ("@x at 3 Press.Count(job = @Other, left = 3)", "NotApplicable"),
    ("@x at 3 Press.Count(job = @Book, left = 6)", "NotApplicable"),
    ("@x at 2 reverse @a by Press", "StaleRevision"),
    ("@a at 1 Press.Count(job = @Book, left = 7)", "ConflictingId"),
    ("@b at 2 Press.Count(job = @Book, left = 5)", "Duplicate")
  ).foreach: (post, reason) =>
    test(s"preserve balance on $post"):
      printing.map: code =>
        val result = simulate(code, s"$two $post")
        assert(
          result.endsWith(
            s"reject $reason | revision 3 | pending Produce(job=@Book, left=5, planned=12)"
          ),
          result
        )

  test("changing one of two receipts uses its own quantity even at the same prior balance"):
    printing.map: input =>
      val edit   = "@edit at 3 correct @a by Press to 2"
      val result = simulate(input, s"$two $edit")
      val other  = simulate(input, s"${two.replace("left = 8", "left = 9")} $edit")
      assert(result.endsWith("left=7, planned=12)"), result)
      assert(other.endsWith("left=6, planned=12)"), other)

  test("a reversal uses the corrected credit, and a reversed receipt stays void"):
    printing.map: input =>
      val result = simulate(
        input,
        s"$two @c at 3 correct @a by Press to 6 " +
          "@d at 4 reverse @a by Press @e at 5 correct @a by Press to 4"
      )
      assert(
        result.endsWith(
          "reject ReversedReceipt | revision 5 | pending Produce(job=@Book, left=9, planned=12)"
        ),
        result
      )

  test("quantity adjustments at the 32-bit bound preserve exact arithmetic"):
    printing.map: input =>
      val posts = s"$opening $receipt @up at 2 amend by Desk to 2147483647 " +
        "@huge at 3 correct @a by Press to 2147483646 @undo at 4 reverse @a by Press"
      val result = simulate(input, posts)
      assert(result.contains("left=1, planned=2147483647)"), result)
      assert(result.endsWith("left=2147483647, planned=2147483647)"), result)

  test("a rejected pre-issue attempt does not consume an entry ID"):
    printing.map: input =>
      val result = simulate(input, s"@start at 0 amend by Desk to 2 $two")
      assert(result.contains("reject NotPending | revision 0 | pending none"), result)
      assert(result.endsWith("revision 3 | pending Produce(job=@Book, left=5, planned=12)"), result)

  test("a correction cannot impersonate a reversal even with raw integer amounts"):
    IO:
      val journal = new JournalRules[Int, Int, Nothing, Int, Int, String]("A", "B", "C"):
        protected def receive(
            previous: Option[Int],
            event: Int
        ): Either[String, JournalRules.Delivery[Int, Nothing]] =
          Right(JournalRules.Delivery(event, Nil))
        protected def balance(state: Int): Option[JournalRules.Balance] =
          Some(JournalRules.Balance(10, state))
        protected def revise(state: Int, updated: JournalRules.Balance): Option[Int] =
          Some(updated.remaining)
      val book = journal.restore(List(
        journal.event(1, 0, 10),
        journal.event(2, 1, 8),
        journal.event(3, 2, 4)
      )).fold(fail(_), identity)
      List(-1, 0).foreach: n =>
        val result = book.append(journal.correct(4, 3, "B", 2, n))
        assert(result.left.exists(_ == "InvalidBalance"))
      assertEquals(book.append(journal.reverse(4, 3, "C", 2)).toOption.flatMap(_.state), Some(6))

  test("the checker and emitted suites both charge journal steps against their budgets"):
    printing.map: input =>
      val checked = accept(Samples.check(input))
      val history = accept(Parser.events(s"history { $two }"))
      val over    = Scenario.run(checked, Some(history), 2)
      assert(over.left.exists(_.exists(_.code == "V207")), over)
      val defaults = checked.plan.schema.routes.count(r => !checked.plan.activeRoutes(r))
      val total    = checked.examined + defaults + checked.replays.journals.map(_.readings.size).sum
      val output   = ScalaTarget.build(checked, total - 1)
      assert(output.left.exists(_.exists(p =>
        p.code == "V206" && p.message.contains(s"$total inputs")
      )))
      assert(ScalaTarget.build(checked, total).isRight)
      assert(Inspect(checked.plan).contains("history Recount | 14 steps"))

  test("journal declarations and histories cannot be silently removed"):
    printing.map: code =>
      val original = accept(Samples.check(code))
      val stripped = code.take(code.indexOf("journal Produce")).replace("version 1", "version 2")
      val other    = accept(Samples.check(stripped))
      val report =
        Compare(original, other, Verify.DefaultBudget).fold(p => fail(p.message), identity)
      assert(report.broken && report.render.contains("journal was removed"), report)
      val added =
        Compare(other, original, Verify.DefaultBudget).fold(p => fail(p.message), identity)
      assert(added.broken && added.render.contains("no receipt journal"), added)

  private def rejectUpgrade(old: String, updated: String, rules: String, reason: String): Unit =
    val spec = accept(Parser.migration(
      s"edition 1 module Print.Jobs version 1 -> 2 process PrintRun { $rules }"
    ))
    val result = accept(Migration.check(
      accept(Samples.check(old)),
      accept(Samples.check(updated)),
      spec,
      Verify.DefaultBudget
    ))
    assert(result.converter.isEmpty && result.report.render.contains(reason), result.report)

  test("an authority change blocks the converter, even when no example exercises it"):
    printing.map: code =>
      val old = code.take(code.indexOf("history Recount"))
      val updated =
        old.replace("version 1", "version 2").replace("reverse by Press", "reverse by Desk")
      rejectUpgrade(old, updated, "", "authority changed")

  test("a migration cannot change the source of a journaled event outside the commitment"):
    printing.map: code =>
      val original = code.take(code.indexOf("history Recount"))
      val old = original.replace("source Press", "  | Pause\nsource Press")
        .replace(
          "    on Press.Count",
          "    on Desk.Pause -> Active(job, planned, left)\n    on Press.Count"
        )
      val updated = original.replace("version 1", "version 2")
        .replace("sink Packing", "  | Pause\nsink Packing")
        .replace(
          "    on Press.Count",
          "    on Press.Pause -> Active(job, planned, left)\n    on Press.Count"
        )
      rejectUpgrade(old, updated, "source Desk.Pause -> Press.Pause", "source for Desk.Pause")

  test("corrections while stopping affect compensation only after confirmed cancellation"):
    Samples.read("examples/orders/v2.vow").map: code =>
      val tracked = code.take(code.indexOf("expect WorkWhileStopping")) +
        "journal Ship by Order { amend by Shop correct by Depot reverse by Depot }"
      val result = simulate(
        tracked,
        """
        |@a at 0 Shop.Accept(order = @A, total = 12)
        |@b at 1 Depot.Progress(order = @A, units = 7)
        |@c at 2 Shop.Stop
        |@d at 3 correct @b by Depot to 2
        |@e at 4 Depot.Stopped(order = @A, units = 7)
        |@f at 4 Depot.Stopped(order = @A, units = 10)
        |@g at 5 reverse @b by Depot
        |@h at 5 Ledger.Credited(order = @A, units = 10)
        |""".stripMargin
      )
      assert(result.contains("reject NotApplicable | revision 4"), result)
      assert(result.contains("emit Accounts.Restore(order=@A, units=10)"), result)
      assert(result.contains("reject NotPending | revision 5"), result)
      assert(result.endsWith("revision 6 | pending none"), result)

  test("the compiler rejects copying a mutable quantity into a frozen field"):
    printing.map: code =>
      val updated = code.take(code.indexOf("history Recount")).replace("version 1", "version 2")
        .replace(
          "Active(job: Job, planned: Copies, left: Copies)",
          "Active(job: Job, planned: Copies, left: Copies, mirror: Copies)"
        )
        .replace(
          "Active(job, planned, left = planned)",
          "Active(job, planned, left = planned, mirror = planned)"
        )
        .replace("Active(job, planned, left)", "Active(job, planned, left, mirror)")
        .replace(
          "Active(job, planned, left = balance)",
          "Active(job, planned, left = balance, mirror = balance)"
        )
      rejectUpgrade(
        code,
        updated,
        "state Active(job, planned, left) -> Active(job, planned, left, mirror = left)",
        "exactly one copy"
      )
