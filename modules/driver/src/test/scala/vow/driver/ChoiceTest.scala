package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Compare
import vow.Inspect
import vow.Migration
import vow.Problem
import vow.ScalaTarget
import vow.Scenario
import vow.Verify
import vow.syntax.Parser

class ChoiceTest extends CatsEffectSuite:
  private val input = """edition 1 module Test.Options version 1
    |key Job
    |type Mode = Slow | Fast | Hold
    |type Kind = Fast | Slow | Hold
    |type Count = Int[1..3]
    |source Command = Open(mode: Mode, kind: Kind) | Confirm
    |sink Log = Entry(mode: Mode)
    |process Task by Job {
    |  state Ready(mode: Mode) | Done
    |  start Command.Open(mode, kind) -> Ready(mode)
    |  in Ready(mode) {
    |    on Command.Confirm when mode == Fast -> Done emit Log.Entry(mode)
    |    on Command.Confirm when Hold == mode -> reject Paused
    |    expect Command.Confirm when mode == Slow -> reject Unavailable
    |  }
    |  otherwise reject Unavailable
    |}
    |expect Quick {
    |  Command.Open(mode = Fast, kind = Hold) -> Ready(mode = Fast)
    |  Command.Confirm -> Done emit Log.Entry(mode = Fast)
    |}""".stripMargin
  private val mapping = "edition 1 module Test.Options version 1 -> 2 process Task {}"
  private val updated = input.replace("version 1", "version 2")
  private val widened = updated.replace("Slow | Fast", "Archive | Slow | Fast")

  private def accept[A](result: Either[List[Problem], A]): A =
    result.fold(errors => fail(errors.mkString(", ")), identity)

  private def check(source: String): Verify.Checked =
    accept(Samples.check(source))

  private def upgrade(
      next: String,
      spec: String = mapping
  ): Either[List[Problem], Migration.Result] =
    Migration.check(check(input), check(next), accept(Parser.migration(spec)), Verify.DefaultBudget)

  List(
    ("duplicate member", "Slow | Fast", "Fast | Fast", "V101"),
    ("singleton has no separator", "Slow | Fast | Hold", "Slow", "V001"),
    ("missing member", "Slow | Fast | Hold", "Slow | Fast |", "V001"),
    ("choice as identity", "by Job", "by Mode", "V105"),
    ("ordering", "mode == Fast", "mode < Fast", "V108"),
    ("two constants", "mode == Fast", "Slow == Fast", "V109"),
    ("nominal mismatch", "-> Ready(mode)", "-> Ready(mode = kind)", "V110"),
    ("missing trace value", "kind = Hold", "kind", "V114"),
    ("ambiguous", "Hold == mode", "Fast == mode", "V203"),
    ("unmet expectation", "mode == Slow", "mode == Hold", "V204"),
    ("impossible", "Hold == mode", "Hold == mode and mode == Fast", "V205"),
    ("example mismatch", "mode = Fast, kind", "mode = Slow, kind", "V208")
  ).foreach: (name, before, after, code) =>
    test(name):
      IO:
        val source = input.replace(before, after)
        val errors = Samples.check(source).swap.getOrElse(fail(s"Accepted $name"))
        assert(errors.exists(p => p.code == code && p.at.column > 0 && p.at.line > 0), errors)

  List(
    ("numeric choice", "mode == Fast", "mode == 0", "'0' is not a member of Mode"),
    ("unknown guard", "mode == Fast", "mode == Late", "'Late' is not a member of Mode"),
    ("invalid result", "-> Ready(mode)", "-> Ready(mode = Late)", "'Late' is not a member of Mode"),
    (
      "invalid request",
      "Log.Entry(mode)",
      "Log.Entry(mode = Late)",
      "'Late' is not a member of Mode"
    ),
    (
      "choice as integer",
      "Ready(mode: Mode)",
      "Ready(mode: Count)",
      "Expected Count, found choice 'Fast'"
    ),
    ("bad trace", "kind = Hold", "kind = Unknown", "'Unknown' is not a member of Kind")
  ).foreach: (name, before, after, detail) =>
    test(name):
      IO:
        val errors =
          Samples.check(input.replace(before, after)).swap.getOrElse(fail(s"Accepted $name"))
        assert(
          errors.exists(p =>
            p.code == "V116" && p.at.column > 0 && p.at.line > 0 && p.message.contains(detail)
          ),
          errors
        )

  test("inspection and unknown choices print the available members"):
    IO:
      val result = Inspect(check(input).plan)
      assert(result.contains("type Mode = Fast | Hold | Slow"), result)
      val source = input.replace("mode == Fast", "mode == Later")
      val errors = Samples.check(source).swap.getOrElse(fail("Accepted Later"))
      assert(
        errors.exists(p => p.message.contains("Later") && p.hint.contains("Fast, Hold or Slow")),
        errors
      )

  test("a trace shows both named arguments and the default for an unhandled choice"):
    IO:
      val trace = accept(Parser.events("Command.Open(mode = Slow, kind = Fast) Command.Confirm"))
      val run   = accept(Scenario.run(check(input), Some(trace), Verify.DefaultBudget))
      assert(run.contains("Ready(mode=Slow)") && run.contains("reject Unavailable"), run)

  test("verification budgets cover the complete product"):
    IO:
      val plan    = accept(Samples.plan(input))
      val limited = accept(Verify(plan, 11))
      assert(limited.unresolved.exists(_.code == "V202"))
      val exact = accept(Verify(plan, 12))
      assertEquals(exact.examined, 12)
      assert(exact.proved)

  test("reordering members preserves declarations and behavior"):
    IO:
      val reordered = updated.replace("Slow | Fast | Hold", "Hold | Slow | Fast")
      val report = Compare(check(input), check(reordered), Verify.DefaultBudget)
        .fold(p => fail(p.message), identity)
      assertEquals(report.changes, Nil)
      assert(!report.broken)

  test("counterexamples name the affected choice"):
    IO:
      val next = updated.replace("reject Paused", "reject Closed")
      val report = Compare(check(input), check(next), Verify.DefaultBudget)
        .fold(p => fail(p.message), identity)
      assert(report.render.contains("Ready(mode=Hold)"), report.render)

  test("new members cannot reinterpret old events, expectations or trace samples"):
    IO:
      val conversion = accept(upgrade(widened))
      assertEquals(conversion.report.changes, Nil)
      val source = conversion.converter.getOrElse(fail(conversion.report.render)).source
      assert(source.contains("case Previous.Mode.Hold => Current.Mode.Hold"), source)
      assert(source.contains("Some(Current.State.Ready(migrateMode(saved.mode)))"), source)
      assert(!source.contains("ordinal"), source)
      val changed = widened.replace("reject Paused", "reject Changed")
      val result  = accept(upgrade(changed))
      assert(result.report.broken && result.report.render.contains("mode=Hold"), result.report)
      assert(result.converter.isEmpty)

  test("a removed member fails even if no handler names it"):
    IO:
      val next   = updated.replace("Fast | Slow | Hold", "Fast | Hold")
      val errors = upgrade(next).swap.getOrElse(fail("Accepted a narrowed type"))
      assert(
        errors.exists(p =>
          p.code == "V307" && p.message.contains("Kind") && p.hint.contains("Slow")
        ),
        errors
      )

  test("migration defaults must belong to the target choice"):
    IO:
      val spec   = mapping.replace("{}", "{ state Ready(mode) -> Ready(mode = Invalid) }")
      val errors = upgrade(updated, spec).swap.getOrElse(fail("Accepted an invalid default"))
      assert(errors.exists(_.code == "V116"), errors)

  test("an enum is emitted as a Scala enum with typed constants"):
    IO:
      val checked   = check(input)
      val generated = accept(ScalaTarget.build(checked, Verify.DefaultBudget))
      assert(generated.code.source.contains("enum Mode derives CanEqual:"))
      assert(generated.code.source.contains("saved.mode == Mode.Fast"))
      assert(generated.checks.source.contains("D.Mode.Slow"))
