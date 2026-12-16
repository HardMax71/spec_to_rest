package vow

import cats.data.Validated
import cats.syntax.all.*
import vow.Resolve.Checked
import vow.Resolve.Environment
import vow.Resolve.Matched
import vow.Resolve.Resolver
import vow.Resolve.Slot

private[vow] object DecisionRules:
  def resolve(
      resolver: Resolver,
      state: Matched[Name],
      decision: Source.Decision
  ): Checked[List[Rule]] =
    val pairs =
      decision.matching.map(name => Source.Binding(name, name.copy(text = "paired_" + name.text)))
    val input = decision.input.copy(entries = decision.input.entries ++ pairs)
    val existing = decision.matching.traverse_ : n =>
      val found =
        state.shape.fields.zip(state.arguments).exists((field, b) =>
          field.name == n.text && b.text == n.text
        )
      Validated.condNec(
        found,
        (),
        n.error(
          "V148",
          s"No saved field named ${n.text} to match.",
          "Bind the saved field by its own name."
        )
      )
    val event = resolver.matchFields(input, resolver.layout.inputs, "source event")
    (existing *> event).andThen: matched =>
      val route = Route(Some(state.shape), matched.shape)
      val names = state.arguments ++ matched.arguments
      resolver.bind(names, route.fields).andThen: env =>
        val same = pairs.traverse: pair =>
          resolver.test(Source.Test(pair.value, pair.field.copy(text = "=="), pair.field), env)
        val required = decision.requirement.fold(List.empty[Source.Test])(_.tests)
        val checks   = required.traverse(test => resolver.test(test, env))
        val group    = new DecisionRules(resolver, route, env, names.map(_.text), input.name.at)
        (same, checks).tupled.andThen: (matches, eligibility) =>
          group.resolve(decision, matches, eligibility)

final private class DecisionRules(
    resolver: Resolver,
    route: Route,
    env: Environment,
    names: Vector[String],
    owner: Position
):
  private def rule(at: Name, tests: List[Test], action: Action, unless: List[Test] = Nil): Rule =
    Rule(at.at, route, tests, action, None, false, names, Some(owner), unless)

  def resolve(
      decision: Source.Decision,
      matches: List[Test],
      checks: List[Test]
  ): Checked[List[Rule]] =
    val mismatch = decision.matching.headOption.map: field =>
      rule(field, Nil, Action.Reject(decision.mismatch.text), unless = matches)
    val ineligible = decision.requirement.map: requirement =>
      rule(requirement.refusal, matches, Action.Reject(requirement.refusal.text), unless = checks)
    val prefix = matches ++ checks
    val answers = decision.answers match
      case Source.Answers.Direct(answer) =>
        resolver.action(answer.result, env).map(action => List(rule(answer.at, prefix, action)))
      case Source.Answers.Guarded(branches, otherwise) =>
        branches.flatTraverse(branch => guarded(branch, otherwise, prefix))
      case selection: Source.Answers.Dispatch => dispatch(selection, prefix)
    answers.map(rules => mismatch.toList ++ ineligible ++ rules)

  final private case class ResolvedAnswer(at: Name, action: Action)

  private def guarded(
      branch: Source.Branch,
      otherwise: Option[Source.Answer],
      prefix: List[Test]
  ): Checked[List[Rule]] =
    val conditions = branch.tests.traverse(test => resolver.test(test, env))
    val result     = resolver.action(branch.result, env)
    val fallback = otherwise.traverse: answer =>
      resolver.action(answer.result, env).map(ResolvedAnswer(answer.at, _))
    (conditions, result, fallback).mapN: (guards, action, alternative) =>
      val selected = rule(branch.at, prefix ++ guards, action)
      val otherwiseRule =
        alternative.map(answer => rule(answer.at, prefix, answer.action, unless = guards))
      selected :: otherwiseRule.toList

  private def argument(name: Name): Checked[Slot] =
    env.get(name.text).toValidNec(name.error("V113", s"Unknown field '${name.text}'."))

  final private case class Subject(value: Atom, kind: String)

  private def subject(selection: Source.Answers.Dispatch): Checked[Subject] =
    val name = selection.subject
    val args = selection.args
    if args.isEmpty then argument(name).map(slot => Subject(Atom.Slot(slot.index), slot.kind))
    else
      resolver.policies.get(name.text) match
        case None => name.error("V143", s"Unknown policy '${name.text}'.").invalidNec
        case Some(policy) if policy.parameters.size != args.size =>
          name.error("V143", s"Policy ${policy.name} needs ${policy.parameters.size} arguments.").invalidNec
        case Some(policy) =>
          val slots = args.toVector.zip(policy.parameters).traverse: (arg, param) =>
            argument(arg).andThen: slot =>
              Validated.condNec(
                slot.kind == param.kind,
                slot.index,
                arg.error(
                  "V110",
                  s"Expected ${param.kind} for '${param.name}', found ${slot.kind}."
                )
              )
          slots.map(indices => Subject(Atom.Call(policy, indices), policy.output))

  private def dispatch(
      selection: Source.Answers.Dispatch,
      prefix: List[Test]
  ): Checked[List[Rule]] =
    subject(selection).andThen: matched =>
      val coverage = Policy.choices(resolver.layout, matched.kind, selection.subject).andThen:
        members =>
          Policy.cover(
            selection.subject,
            matched.kind,
            members,
            selection.answers.flatMap(_.labels)
          )
      val actions = selection.answers.flatTraverse: arm =>
        resolver.action(arm.result, env).map: action =>
          arm.labels.map: label =>
            val is = Test(matched.value, Comparison.Eq, Atom.Member(matched.kind, label.text))
            rule(label, prefix :+ is, action)
      coverage *> actions
