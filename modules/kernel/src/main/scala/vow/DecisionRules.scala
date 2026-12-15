package vow

import cats.data.Validated
import cats.syntax.all.*
import vow.Resolve.Checked
import vow.Resolve.Environment
import vow.Resolve.Resolver

private[vow] object DecisionRules:
  def resolve(
      resolver: Resolver,
      state: (Shape, Vector[Name]),
      decision: Source.Decision
  ): Checked[List[Rule]] =
    val (saved, bindings) = state
    val pairs             = decision.matching.map(n => n -> n.copy(text = "paired_" + n.text))
    val input             = decision.input.copy(entries = decision.input.entries ++ pairs)
    val existing = decision.matching.traverse_ : n =>
      val found =
        saved.fields.zip(bindings).exists((field, b) => field.name == n.text && b.text == n.text)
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
    (existing, event).tupled.andThen: (_, shape) =>
      val route = Route(Some(saved), shape._1)
      val names = bindings ++ shape._2
      resolver.bind(names, route.fields).andThen: env =>
        val same = pairs.traverse: (field, alias) =>
          resolver.test(Source.Test(alias, field.copy(text = "=="), field), env)
        val required = decision.required.traverse(resolver.test(_, env))
        (same, required).tupled.andThen: (matches, checks) =>
          val group = new DecisionRules(resolver, route, env, names.map(_.text), input.name.at)
          val mismatch = decision.matching.headOption.map(n =>
            group.refuse(n, Nil, matches, decision.mismatch)
          )
          val ineligible = decision.refusal.map(n => group.refuse(n, matches, checks, n))
          val answers = decision.dispatch match
            case Some(dispatch) => group.dispatch(dispatch, matches ++ checks)
            case None           => group.branches(decision, matches ++ checks)
          answers.map(mismatch.toList ++ ineligible.toList ++ _)

final private class DecisionRules(
    resolver: Resolver,
    route: Route,
    env: Environment,
    names: Vector[String],
    owner: Position
):
  private def rule(at: Name, tests: List[Test], action: Action, unless: List[Test] = Nil): Rule =
    Rule(at.at, route, tests, action, None, false, names, Some(owner), unless)

  def refuse(at: Name, prefix: List[Test], unless: List[Test], reason: Name): Rule =
    rule(at, prefix, Action.Reject(reason.text), unless)

  def branches(decision: Source.Decision, prefix: List[Test]): Checked[List[Rule]] =
    decision.branches.flatTraverse: (n, tests, result) =>
      val conditions = tests.traverse(resolver.test(_, env))
      val yes        = resolver.action(result, env)
      val no         = decision.other.traverse((at, action) => resolver.action(action, env).map(at -> _))
      (conditions, yes, no).mapN: (guards, main, other) =>
        rule(n, prefix ++ guards, main) :: other.toList.map((at, action) =>
          rule(at, prefix, action, guards)
        )

  private def argument(n: Name): Checked[(Int, String)] =
    env.get(n.text).toValidNec(n.error("V113", s"Unknown field '${n.text}'."))

  private def subject(d: Source.Dispatch): Checked[(Atom, String)] =
    val n = d.subject
    if d.args.isEmpty then argument(n).map((i, kind) => (Atom.Slot(i), kind))
    else
      resolver.policies.get(n.text) match
        case None => n.error("V143", s"Unknown policy '${n.text}'.").invalidNec
        case Some(p) if p.parameters.size != d.args.size =>
          n.error("V143", s"Policy ${p.name} needs ${p.parameters.size} arguments.").invalidNec
        case Some(p) =>
          val args = d.args.zip(p.parameters).traverse: (arg, param) =>
            argument(arg).andThen: (index, kind) =>
              Validated.condNec(
                kind == param.kind,
                index,
                arg.error("V110", s"Expected ${param.kind} for '${param.name}', found $kind.")
              )
          args.map(indices => Atom.Call(p, indices.toVector) -> p.output)

  def dispatch(d: Source.Dispatch, prefix: List[Test]): Checked[List[Rule]] =
    subject(d).andThen: (value, kind) =>
      val coverage = Policy.choices(resolver.layout, kind, d.subject).andThen: members =>
        Policy.cover(d.subject, kind, members, d.answers.flatMap(_._1))
      val actions = d.answers.flatTraverse: (labels, result) =>
        resolver.action(result, env).map: action =>
          labels.map: label =>
            val is = Test(value, Comparison.Eq, Atom.Member(kind, label.text))
            rule(label, prefix :+ is, action)
      (coverage, actions).mapN((_, rules) => rules)
