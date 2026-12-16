package vow

import vow.isabelle.DecisionCore as Core

private[vow] object DecisionCompiler:
  type Condition           = Core.condition[Test]
  type Row                 = Core.row[Route, Condition, Cell.Selection]
  private type Instruction = Core.instruction[Route, Condition, Cell.Selection, Test]

  def lower(rules: List[Rule]): List[Row] =
    Core.lower(instructions(rules))

  final case class Guard(conditions: List[Condition]):
    def matches(values: Vector[Scalar]): Boolean =
      Core.accepts_guards[Test](test => test.matches(values), conditions)

    def rewrite(transform: Test => Test): Guard =
      Guard(conditions.map:
        case Core.Guard(test)   => Core.Guard(transform(test))
        case Core.Unless(tests) => Core.Unless(tests.map(transform))
      )

  def probes(rules: List[Rule]): List[Guard] =
    Core.guard_probes(instructions(rules)).filter(_.nonEmpty).distinct.map(Guard.apply)

  private def instructions(rules: List[Rule]): List[Instruction] =
    rules.map: rule =>
      def select(action: Action): Cell.Selection =
        Cell.Selection(rule, action)
      val answer = select(rule.result)
      val other  = rule.alternative.map(select)
      val instruction: Instruction =
        if rule.expectation then Core.Expect(rule.route, rule.tests, answer, other)
        else Core.Handle(rule.route, rule.conditions, answer, other)
      instruction

  final class Handlers(rules: List[Rule]):
    private val source = instructions(rules)

    def applicable(cell: Cell): List[Cell.Selection] =
      Core.selected[Route, Condition, Cell.Selection, Test](
        route => route == cell.route,
        condition => Core.guard_holds[Test](test => test.matches(cell.values), condition),
        source
      )

  def answer(rule: Rule, values: Vector[Scalar]): Option[Action] =
    Core.action_if(applies(rule, values), rule.result, rule.alternative)

  def choose(cell: Cell, plan: Plan): Option[Cell.Selection] =
    def matches(condition: Condition): Boolean =
      Core.guard_holds[Test](test => test.matches(cell.values), condition)
    Core.first_match[Route, Condition, Cell.Selection](
      route => route == cell.route,
      matches,
      plan.compiled
    )

  def guards(positive: List[Test], negative: List[Test]): List[Condition] =
    Core.conditions(positive, negative)

  def applies(rule: Rule, values: Vector[Scalar]): Boolean =
    Core.accepts_guards[Test](test => test.matches(values), rule.conditions)
