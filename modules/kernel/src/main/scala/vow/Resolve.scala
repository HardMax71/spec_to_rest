package vow

import cats.data.Validated
import cats.data.ValidatedNec
import cats.syntax.all.*

object Resolve:
  private[vow] type Checked[A]  = ValidatedNec[Problem, A]
  private[vow] type Environment = Map[String, (Int, String)]

  def apply(file: Source.File): Either[List[Problem], Plan] =
    link(file, Map.empty, file.digest)

  private[vow] def link(
      file: Source.File,
      modules: Map[String, Modules.Library],
      digest: String
  ): Either[List[Problem], Plan] =
    val version      = header(file.edition, file.version)
    val declarations = Modules.scope(file.imports, file.domains, file.ports, modules, None)
    val compiled = declarations.andThen: scope =>
      val key =
        scope.names.get(file.key.text).filter(kind => scope.domains.get(kind).contains(Domain.Key))
          .toValidNec(file.key.error("V105", s"Declare 'key ${file.key.text}' for this process."))
      val expanded = file.states.map(s => s.copy(fields = file.fixed ++ s.fields))
      (key, variants(expanded, scope.names)).tupled.andThen: (id, states) =>
        val schema = scope.schema(id, states)
        val fields = states.head.fields.take(file.fixed.size).toList
        val fromStart = file.fixed.traverse_ : (field, _) =>
          val bound =
            file.start.input.entries.exists((n, v) => n.text == field.text && v.text == n.text)
          Validated.condNec(
            bound,
            (),
            field.error(
              "V144",
              s"Bind fixed field '${field.text}' by name on ${file.start.input.name.text}."
            )
          )
        (fromStart, Policy.resolve(file.policies, schema, scope.names)).mapN: (_, policies) =>
          (schema, scope.sources, fields, policies)
    val resolved = compiled.andThen: (layout, sources, fields, policies) =>
      val resolver           = new Resolver(layout, file.fixed.map(_._1), policies)
      val first              = resolver.handler(None, file.start)
      val later              = file.blocks.traverse(resolver.block)
      val (journals, traces) = file.examples.partition(_._2.posts.nonEmpty)
      val examples           = traces.traverse((name, trace) => Scenario.resolve(layout, Some(name), trace))
      val commitments = Commitment.resolve(file.commitments, layout).andThen: duties =>
        file.journal.traverse(JournalPolicy.resolve(_, layout, duties)).andThen: policy =>
          val stable = policy.traverse_ : journal =>
            file.fixed.zip(fields).traverse_ : (decl, field) =>
              Validated.condNec(
                field != journal.left && field != journal.total,
                (),
                decl._1.error(
                  "V145",
                  s"The journal can change '${field.name}'.",
                  "Remove fixed and keep the field in each state that needs it."
                )
              )
          val histories = journals.traverse((name, trace) =>
            Ledger.resolve(layout, policy, Some(name), trace.posts)
          )
          (stable, histories).mapN((_, rows) => (duties, policy, rows))
      (first, later, unique(file.examples.map(_._1)), examples, commitments).mapN:
        (start, rest, _, cases, duties) =>
          (
            layout,
            start :: rest.flatten,
            cases,
            sources,
            duties,
            fields,
            file.policies.map(p => policies(p.name.text))
          )
    (version, resolved).mapN {
      case (
            v,
            (layout, rules, scenarios, sources, (duties, journal, histories), fields, policies)
          ) =>
        new Plan(
          file.module,
          v,
          file.process.text,
          layout,
          rules,
          sources,
          file.fallback.text,
          file.fallback.at,
          scenarios,
          digest,
          Modules.pins(modules),
          duties,
          journal,
          histories,
          fields,
          policies
        )
    }.toEither.leftMap(_.toChain.toList)

  private[vow] def header(edition: Name, version: Name): Checked[Int] =
    val supported = Validated.condNec(
      edition.text == "1",
      (),
      edition.error("V002", "Only edition 1 is supported.")
    )
    val revision = number(version).andThen: v =>
      Validated.condNec(v > 0, v, version.error("V003", "A module version must be positive."))
    (supported, revision).mapN((_, v) => v)

  private[vow] def unique(names: List[Name]): Checked[Unit] =
    val seen = scala.collection.mutable.Set.empty[String]
    names.traverse_ : n =>
      Validated.condNec(
        seen.add(n.text),
        (),
        n.error(
          "V101",
          s"Duplicate name '${n.text}'.",
          "Use a different name or bind the field with 'as'."
        )
      )

  private def number(n: Name): Checked[Int] =
    n.text.toIntOption.toValidNec(n.error("V102", "Expected an integer between 0 and 2147483647."))

  private[vow] def domain(d: Source.Domain): Checked[(String, Domain)] =
    val kind = d.definition match
      case Source.Definition.Instant => Domain.Instant.validNec[Problem]
      case Source.Definition.Key     => Domain.Key.validNec[Problem]
      case Source.Definition.Choice(members) =>
        unique(members).as(Domain.Choice(members.map(_.text).sorted.toVector))
      case Source.Definition.Fixed(lo, hi) =>
        val scale = lo.text.split('.').last.length
        val data =
          for
            low  <- Numbers.parse(lo.text, scale)
            high <- Numbers.parse(hi.text, scale)
            if scale <= 9 && low <= high
          yield Domain.Range(low, high, scale)
        data.toValidNec(lo.error(
          "V134",
          "Use matching decimal scales of 1-9 places and ordered bounds up to 2147483647 minor units."
        ))
      case Source.Definition.Series(members, length) =>
        (unique(members), length.traverse(number)).tupled.andThen: (_, size) =>
          val max = size.getOrElse(1)
          Validated.condNec(
            max > 0 && max <= 32,
            Domain.Series(members.map(_.text).sorted.toVector, max, length.isEmpty),
            d.name.error("V135", "Use a sequence length between 1 and 32.")
          )
      case Source.Definition.Range(lo, hi) =>
        (number(lo), number(hi)).tupled.andThen: (low, high) =>
          Validated.condNec(
            low <= high,
            Domain.Range(low, high),
            lo.error("V103", s"Empty range $low..$high.")
          )
    kind.map(d.name.text -> _)

  private def suggestion(word: String, names: Set[String], fallback: => String): String =
    def close(candidate: String): Boolean =
      val (a, b) = if word.length <= candidate.length then (word, candidate) else (candidate, word)
      if a.length < 3 || b.length - a.length > 1 then false
      else
        val i = a.indices.find(i => a(i) != b(i)).getOrElse(a.length)
        b.drop(i + 1) == a.drop(if a.length == b.length then i + 1 else i)
    names.iterator.filter(close).take(2).toList match
      case suggestion :: Nil => s"Did you mean '$suggestion'?"
      case _                 => fallback

  private[vow] def variants(
      vs: List[Source.Variant],
      names: Map[String, String]
  ): Checked[List[Shape]] =
    def shape(v: Source.Variant): Checked[Shape] =
      val fields = v.fields.traverse: (field, kind) =>
        names.get(kind.text).map(Field(field.text, _)).toValidNec(
          kind.error(
            "V104",
            s"Unknown type '${kind.text}'.",
            suggestion(kind.text, names.keySet, "Declare the type locally or import it by name.")
          )
        )
      (unique(v.fields.map(_._1)), fields).mapN((_, fs) => Shape(v.name.text, fs.toVector))
    (unique(vs.map(_.name)), vs.traverse(shape)).mapN((_, ss) => ss)

  final private[vow] class Resolver(
      private[vow] val layout: Schema,
      fixed: List[Name] = Nil,
      private[vow] val policies: Map[String, Policy] = Map.empty
  ):
    private def withFixed(pattern: Source.Pattern): Checked[Source.Pattern] =
      val repeated = pattern.entries.map(_._1).find(n => fixed.exists(_.text == n.text))
      repeated match
        case Some(field) =>
          field.error(
            "V146",
            s"'${field.text}' is fixed for the whole case.",
            "Leave it out of state patterns and moves. It is carried forward automatically."
          ).invalidNec
        case None =>
          pattern.copy(entries = fixed.map(n => n -> n) ++ pattern.entries).validNec

    private[vow] def matchFields(
        pattern: Source.Pattern,
        options: List[Shape],
        kind: String
    ): Checked[(Shape, Vector[Name])] =
      val name = pattern.name
      val found = options.find(_.name == name.text).toValidNec(
        name.error(
          "V106",
          s"Unknown $kind '${name.text}'.",
          suggestion(
            name.text,
            options.map(_.name).toSet,
            if options.isEmpty then s"Declare a $kind first."
            else "Available names include " + options.take(6).map(_.name).mkString(", ") + "."
          )
        )
      )
      found.andThen: shape =>
        val supplied = pattern.entries.map((field, value) => field.text -> value).toMap
        val expected = shape.fields.map(_.name)
        val missing  = expected.filterNot(supplied.contains)
        val extra    = pattern.entries.map(_._1).filterNot(n => expected.contains(n.text))
        val mismatch = Validated.condNec(
          missing.isEmpty && extra.isEmpty,
          (),
          name.error(
            "V107",
            s"Wrong fields for ${name.text}.",
            s"Expected (${expected.mkString(", ")}), got (${pattern.entries.map(_._1.text).mkString(", ")})."
          )
        )
        (unique(pattern.entries.map(_._1)), mismatch).mapN((_, _) =>
          shape -> expected.flatMap(supplied.get)
        )

    def block(b: Source.Block): Checked[List[Rule]] =
      val patterns = b.state :: b.peers
      val shapes =
        patterns.traverse(p => withFixed(p).andThen(matchFields(_, layout.states, "state")))
      (unique(patterns.map(_.name)), shapes).tupled.andThen: (_, rows) =>
        def signature(row: (Shape, Vector[Name])) =
          row._1.fields.zip(row._2).map((field, binding) =>
            (field.name, field.kind, binding.text)
          ).toSet
        val compatible = rows.map(signature).distinct.size == 1
        if !compatible then
          b.state.name.error("V147", "Shared states must bind the same fields and types.").invalidNec
        else
          rows.flatTraverse: row =>
            val ordinary = b.handlers.traverse(handler(Some(row), _))
            val grouped  = b.decisions.flatTraverse(d => DecisionRules.resolve(this, row, d))
            (ordinary, grouped).mapN((a, b) => (a ++ b).sortBy(r => (r.at.line, r.at.column)))

    def handler(state: Option[(Shape, Vector[Name])], h: Source.Handler): Checked[Rule] =
      matchFields(h.input, layout.inputs, "source event").andThen: (event, bound) =>
        val route = Route(state.map(_._1), event)
        val names = state.toVector.flatMap(_._2) ++ bound
        bind(names, route.fields).andThen: env =>
          val tests = h.tests.traverse(test(_, env))
          val main  = action(h.result, env)
          val other = h.alternative.traverse(action(_, env))
          (tests, main, other).mapN(Rule(
            h.input.name.at,
            route,
            _,
            _,
            _,
            h.expectation,
            names.map(_.text)
          ))

    private[vow] def bind(names: Vector[Name], fields: Vector[Field]): Checked[Environment] =
      unique(names.toList).map: _ =>
        names.zip(fields).zipWithIndex.map { case ((n, f), i) =>
          n.text -> (i, f.kind)
        }.toMap

    def mapping(
        rule: Source.Mapping,
        prior: List[Shape],
        current: List[Shape],
        previous: Schema
    ): Checked[(Shape, Construct)] =
      val role = rule.group.label
      matchFields(rule.before, prior, s"old $role").andThen: (shape, names) =>
        bind(names, shape.fields).andThen: env =>
          construct(rule.after, current, s"new $role", env, Some(previous)).map(shape -> _)

    private def construct(
        p: Source.Pattern,
        options: List[Shape],
        role: String,
        env: Environment,
        previous: Option[Schema] = None
    ): Checked[Construct] =
      matchFields(p, options, role).andThen: (shape, args) =>
        val values = args.zip(shape.fields).traverse: (arg, f) =>
          p.expressions.get(f.name) match
            case None => atom(arg, f.kind, env)
            case Some(Source.Expression.Select(condition, yes, no)) =>
              val source = previous.fold(this)(new Resolver(_))
              (source.test(condition, env), atom(yes, f.kind, env), atom(no, f.kind, env)).mapN(
                Atom.Select.apply
              )
            case Some(Source.Expression.Calculate(a, op, b)) =>
              layout.domains(f.kind) match
                case Domain.Range(low, high, scale) if scale == 0 || op.text != "*" =>
                  (atom(a, f.kind, env), atom(b, f.kind, env)).mapN(Atom.Calculate(
                    f.kind,
                    _,
                    op.text,
                    _,
                    low,
                    high
                  ))
                case _ => op.error(
                    "V136",
                    "Use + or - on an integer or decimal, or * on an integer."
                  ).invalidNec
        values.map(Construct(shape, _))

    private[vow] def action(a: Source.Action, env: Environment): Checked[Action] =
      a match
        case Source.Action.Reject(reason) => Action.Reject(reason.text).validNec
        case Source.Action.Move(state, requests) =>
          (
            withFixed(state).andThen(construct(_, layout.states, "state", env)),
            requests.traverse(construct(_, layout.requests, "sink request", env))
          ).mapN(Action.Move.apply)

    private[vow] def test(t: Source.Test, env: Environment): Checked[Test] =
      val inferred = env.get(t.left.text).orElse(env.get(t.right.text)).map(_._2)
      val op       = Comparison.values.find(_.symbol == t.op.text)
      (inferred, op) match
        case (Some(kind), Some(compare)) =>
          val allowed =
            if compare == Comparison.Eq || compare == Comparison.Ne then compare.validNec[Problem]
            else
              layout.domains(kind) match
                case Domain.Instant | Domain.Range(_, _, _) => compare.validNec[Problem]
                case Domain.Key =>
                  t.op.error("V108", s"Key $kind supports only == and !=.").invalidNec
                case Domain.Series(_, _, _) =>
                  t.op.error("V108", s"$kind supports only == and !=.").invalidNec
                case Domain.Choice(_) =>
                  t.op.error("V108", s"Choice $kind supports only == and !=.").invalidNec
          (atom(t.left, kind, env), allowed, atom(t.right, kind, env)).mapN(Test.apply)
        case _ => t.left.error(
            "V109",
            "A comparison needs a bound field.",
            "Use a field from the current state or input."
          ).invalidNec

    private def atom(n: Name, expected: String, env: Environment): Checked[Atom] =
      env.get(n.text) match
        case Some((index, actual)) =>
          Validated.condNec(
            expected == actual,
            Atom.Slot(index),
            n.error("V110", s"Expected $expected, found $actual in '${n.text}'.")
          )
        case None if n.text.startsWith("[") => items(n, expected).map(Atom.Items(expected, _))
        case None if n.text.headOption.exists(_.isDigit) && n.text.endsWith("ms") =>
          n.error(
            "V129",
            "Timestamp literals belong in examples and histories.",
            "Use a typed instant field in a decision or migration."
          ).invalidNec
        case None if n.text.headOption.exists(_.isDigit) =>
          literal(n, expected).map(Atom.Number.apply)
        case None if n.text.headOption.exists(_.isUpper) =>
          member(n, expected).map(Atom.Member(expected, _))
        case _ => n.error(
            "V113",
            s"Unknown field '${n.text}'.",
            "Bound here: " + env.keys.toList.sorted.mkString(", ")
          ).invalidNec

    private[vow] def member(n: Name, expected: String): Checked[String] =
      layout.domains(expected) match
        case Domain.Choice(members) if members.contains(n.text) => n.text.validNec
        case Domain.Choice(members)                             => unknownMember(n, expected, members).invalidNec
        case _ => n.error(
            "V116",
            s"Expected $expected, found choice '${n.text}'.",
            "Only a named choice can accept a capitalized value."
          ).invalidNec

    private def unknownMember(n: Name, expected: String, members: Vector[String]): Problem =
      n.error(
        "V116",
        s"'${n.text}' is not a member of $expected.",
        "Choose " + members.init.mkString(", ") + " or " + members.last + "."
      )

    private[vow] def items(n: Name, expected: String): Checked[Vector[String]] =
      val data   = n.text.drop(1).dropRight(1)
      val values = if data.isEmpty then Vector.empty else data.split(',').toVector
      layout.domains(expected) match
        case Domain.Series(names, limit, _)
            if values.length <= limit && values.forall(names.contains) => values.validNec
        case domain => n.error(
            "V135",
            s"Invalid value ${n.text} for $expected. Expected ${domain.describe}."
          ).invalidNec

    private[vow] def literal(n: Name, expected: String): Checked[Int] =
      layout.domains(expected) match
        case Domain.Choice(members) => unknownMember(n, expected, members).invalidNec
        case Domain.Instant => n.error(
            "V129",
            s"Expected an instant of type $expected, found a number.",
            "Supply a typed field, or use a timestamp such as 1700000000000ms in a history."
          ).invalidNec
        case Domain.Key             => n.error("V112", s"A number cannot provide a $expected key.").invalidNec
        case Domain.Series(_, _, _) => n.error("V135", s"Use brackets for $expected.").invalidNec
        case Domain.Range(lo, hi, scale) =>
          Numbers.parse(n.text, scale).toValidNec(n.error(
            "V102",
            s"Expected $expected with $scale decimal places and at most 2147483647 minor units."
          )).andThen: value =>
            Validated.condNec(
              lo <= value && value <= hi,
              value,
              n.error(
                "V111",
                s"${n.text} is outside $expected (${Numbers.render(lo, scale)}..${Numbers.render(hi, scale)})."
              )
            )
