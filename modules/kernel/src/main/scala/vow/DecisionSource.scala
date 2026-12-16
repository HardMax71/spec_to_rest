package vow

import vow.isabelle.DecisionCore as Core
import vow.isabelle.DecisionCore.explode

private[vow] object DecisionSource:
  private type Text       = List[Core.CodeUnit]
  private type Binding    = (Text, List[(Text, Option[Text])])
  private type Assignment = (Text, List[(Text, Option[Core.rhs])])
  private type Condition  = (Core.operand, (Text, Core.operand))
  private type Column     = (Text, (Text, (Text, Boolean)))

  private def text(name: Name): Text =
    explode(name.text)

  private def operand(name: Name): Core.operand =
    val raw = name.text
    if raw.startsWith("[") then
      val items = raw.drop(1).dropRight(1).split(',').toList.filter(_.nonEmpty)
      Core.Sequence(items.map(explode))
    else Core.Word(text(name))

  private def test(check: Source.Test): Condition =
    operand(check.left) -> (text(check.op) -> operand(check.right))

  private def binding(pattern: Source.Input): Binding =
    val fields = pattern.entries.map: entry =>
      val alias = Option.when(entry.field.at != entry.value.at)(text(entry.value))
      text(entry.field) -> alias
    text(pattern.name) -> fields

  private def assignment(pattern: Source.Value): Assignment =
    val fields = pattern.entries.map: entry =>
      val expression = entry.value match
        case Source.Expression.Calculate(a, op, b) =>
          Some(Core.Arithmetic(operand(a), text(op), operand(b)))
        case Source.Expression.Select(t, a, b) =>
          Some(Core.Conditional(test(t), operand(a), operand(b)))
        case Source.Expression.Value(value) =>
          Option.when(value.at != entry.field.at)(Core.Value(operand(value)))
      text(entry.field) -> expression
    text(pattern.name) -> fields

  private def answer(action: Source.Action): Core.answer =
    action match
      case Source.Action.Reject(reason) => Core.Deny(text(reason))
      case Source.Action.Move(saved, requests) =>
        Core.Move(assignment(saved), requests.map(assignment))

  private def handler(rule: Source.Handler): Core.statement =
    Core.Rule(
      rule.expectation,
      binding(rule.input),
      rule.tests.map(test),
      answer(rule.result),
      rule.alternative.map(answer)
    )

  def policy(policy: Policy, name: String, names: ScalaTarget.Names): List[String] =
    def branch(tree: Policy.Tree): Core.policy_tree =
      tree match
        case Policy.Tree.Answer(member) => Core.Yield(explode(member))
        case Policy.Tree.Match(i, arms) =>
          val cases = arms.map(arm => arm.labels.map(explode) -> branch(arm.result))
          Core.Switch(explode(policy.parameters(i).name), cases)
    val parameters = policy.parameters.toList.map: field =>
      val bindingName = explode(ScalaTarget.binding(field.name))
      explode(field.name) -> (explode(field.kind) -> (bindingName -> explode(
        names.typeName(field.kind)
      )))
    val output = explode(names.typeName(policy.output))
    val definition = explode(name) -> (parameters -> (explode(policy.output) -> (output -> (branch(
      policy.body
    ) -> true))))
    "" :: Core.render_policy(definition).map(Core.implode)

final private[vow] class DecisionSource(plan: Plan, names: ScalaTarget.Names):
  import DecisionSource.Column
  import DecisionSource.Text
  import DecisionSource.answer
  import DecisionSource.binding
  import DecisionSource.handler
  import DecisionSource.test
  import DecisionSource.text

  private val file = plan.source

  private def layout(
      shapes: List[Shape],
      name: Shape => String = _.name
  ): List[(Text, List[Column])] =
    shapes.map: shape =>
      val fields = shape.fields.toList.map: field =>
        val optional = plan.schema.domains(field.kind) match
          case Domain.Series(_, _, opt) => opt
          case _                        => false
        val column = explode(ScalaTarget.fieldName(field))
        explode(field.name) -> (column -> (explode(names.typeName(field.kind)) -> optional))
      explode(name(shape)) -> fields

  private lazy val types = plan.rules.flatMap: rule =>
    rule.tests.collect { case Test(_, _, Atom.Member(kind, _)) => rule.at -> names.typeName(kind) }
  .toMap

  private def group(decision: Source.Decision): Core.statement =
    val mismatch = Option.when(decision.mismatch.at != file.fallback.at)(text(decision.mismatch))
    val guards   = decision.requirement.toList.flatMap(_.tests).map(test)
    val denied   = decision.requirement.map(req => text(req.refusal))
    val choices = decision.answers match
      case dispatch: Source.Answers.Dispatch =>
        val arms = dispatch.answers.map(arm => arm.labels.map(text) -> answer(arm.result))
        val kind = types(dispatch.answers.head.labels.head.at)
        Core.Cases(text(dispatch.subject), dispatch.args.map(text), explode(kind), arms)
      case Source.Answers.Direct(row) => Core.Direct(answer(row.result))
      case Source.Answers.Guarded(rows, otherwise) =>
        val arms = rows.map(row => row.tests.map(test) -> answer(row.result))
        Core.Conditions(arms, otherwise.map(row => answer(row.result)))
    Core.Group(
      binding(decision.input),
      decision.matching.map(text),
      mismatch,
      guards,
      denied,
      choices
    )

  private val blocks = file.blocks.map: block =>
    val rows = block.handlers.map(rule => rule.input.name.at -> handler(rule)) ++
      block.decisions.map(row => row.input.name.at -> group(row))
    val ordered = rows.sortBy((at, _) => (at.line, at.column)).map((_, row) => row)
    (block.state :: block.peers).map(binding) -> ordered

  private val states     = layout(plan.schema.states)
  private val events     = layout(plan.schema.inputs)
  private val requests   = layout(plan.schema.requests)
  private val reason     = text(file.fallback)
  private val program    = handler(file.start) -> (blocks -> reason)
  private lazy val rules = Core.resolve_rules(states, events, requests, program)

  def constructors(group: String, variants: List[Shape], name: Shape => String): List[String] =
    "" :: Core.constructors(explode(group), layout(variants, name)).map(Core.implode)

  def claimsProved: Boolean =
    Core.checked_claims(rules, reason)

  def decision: List[String] =
    Core.compile_source(states, events, requests, program).map(Core.implode)

  def bridge: List[String] =
    "" :: Core.compile_bridge(rules, reason).map(Core.implode)

  def selector: List[Core.block] =
    Core.compile_selector(rules)
