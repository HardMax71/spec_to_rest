package vow.driver

import munit.CatsEffectSuite
import vow.Compare
import vow.Resolve
import vow.Source
import vow.Verify
import vow.syntax.Parser

class ChangeTest extends CatsEffectSuite:

  private enum Result derives CanEqual:
    case Unhandled, Different, Same

  private def outcomes(action: Source.Action): List[Source.Action] =
    action match
      case Source.Action.Reject(_) => Nil
      case Source.Action.Move(state, requests) =>
        val refusal = Source.Action.Reject(state.name.copy(text = "ByPolicy"))
        refusal :: Option.when(requests.nonEmpty)(Source.Action.Move(state, Nil)).toList

  private def variants(h: Source.Handler): List[Source.Handler] =
    val relaxed = if h.alternative.isDefined then Nil
    else
      h.tests.indices.toList.map: i =>
        h.copy(tests = h.tests.patch(i, Nil, 1))
    val primary = outcomes(h.result).map(a => h.copy(result = a))
    val other   = h.alternative.toList.flatMap(outcomes).map(a => h.copy(alternative = Some(a)))
    relaxed ++ primary ++ other

  private def mutations(file: Source.File): List[(Source.File, Result)] =
    val handlers = file.blocks.flatMap(_.handlers)
    val edits =
      for
        (block, i)   <- file.blocks.zipWithIndex
        (handler, j) <- block.handlers.zipWithIndex
        change       <- None :: variants(handler).map(Some(_))
      yield
        val changed = block.copy(handlers = block.handlers.patch(j, change.toList, 1))
        val blocks  = file.blocks.updated(i, changed).filter(_.handlers.nonEmpty)
        val event   = handler.input.name.text
        val unhandled = change.isEmpty && event != file.start.input.name.text &&
          handlers.count(_.input.name.text == event) == 1
        file.copy(blocks = blocks) -> (if unhandled then Result.Unhandled else Result.Different)
    val reordered =
      Option.when(file.blocks.size > 1)(file.copy(blocks = file.blocks.reverse) -> Result.Same)
    edits ++ reordered

  private def compare(original: Verify.Checked, edit: Source.File): Result =
    Resolve(edit).flatMap(Verify(_)) match
      case Left(problems) =>
        assertEquals(problems.map(_.code), List("V201"), edit.module.text)
        Result.Unhandled
      case Right(candidate) =>
        val diff =
          Compare(original, candidate, Verify.DefaultBudget).fold(p => fail(p.message), identity)
        if diff.changes.isEmpty then Result.Same else Result.Different

  test("all 220 research edits preserve the distinction between changed, invalid and reordered"):
    Samples.corpus.map: programs =>
      val results = programs.flatMap: source =>
        val file = Parser.parse(source).fold(errors => fail(errors.toString), identity)
        val checked =
          Resolve(file).flatMap(Verify(_)).fold(errors => fail(errors.toString), identity)
        mutations(file).map: (candidate, expected) =>
          val actual = compare(checked, candidate)
          assertEquals(actual, expected, file.module.text)
          actual
      assertEquals(results.count(_ == Result.Unhandled), 53)
      assertEquals(results.count(_ == Result.Different), 156)
      assertEquals(results.count(_ == Result.Same), 11)
