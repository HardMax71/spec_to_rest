package vow

import cats.data.Validated
import cats.data.ValidatedNec
import cats.syntax.all.*

object Resolve:
  private[vow] type Checked[A] = ValidatedNec[Problem, A]
  final private[vow] case class Slot(index: Int, kind: String)
  private[vow] type Environment = Map[String, Slot]
  final private[vow] case class Matched[A](shape: Shape, arguments: Vector[A])

  extension [A](checked: Checked[A])
    private[vow] def orDiagnostics: Either[List[Problem], A] =
      checked.toEither.leftMap(_.toChain.toList)

  final private case class Declarations(
      schema: Schema,
      sources: Map[String, Name],
      fixed: List[Field],
      policies: List[Policy]
  )
  final private case class Obligations(
      commitments: List[Commitment],
      journal: Option[JournalPolicy],
      histories: List[Ledger.History]
  )
  final private case class Process(
      declarations: Declarations,
      rules: List[Rule],
      scenarios: List[Scenario],
      obligations: Obligations
  )

  def apply(file: Source.File): Either[List[Problem], Plan] =
    link(file, Map.empty, file.digest)

  private[vow] def link(
      file: Source.File,
      modules: Map[String, Modules.Library],
      digest: String
  ): Either[List[Problem], Plan] =
    val version  = header(file.edition, file.version)
    val scope    = Modules.scope(file.imports, file.domains, file.ports, modules, None)
    val resolved = scope.andThen(declarations(file, _)).andThen(process(file, _))
    (version, resolved).mapN { (revision, program) =>
      val declarations = program.declarations
      val obligations  = program.obligations
      new Plan(
        source = file,
        module = file.module,
        version = revision,
        process = file.process.text,
        schema = declarations.schema,
        rules = program.rules,
        sources = declarations.sources,
        fallback = file.fallback.text,
        fallbackAt = file.fallback.at,
        scenarios = program.scenarios,
        digest = digest,
        dependencies = Modules.pins(modules),
        commitments = obligations.commitments,
        journal = obligations.journal,
        histories = obligations.histories,
        fixed = declarations.fixed,
        policies = declarations.policies
      )
    }.orDiagnostics

  private def declarations(file: Source.File, scope: Modules.Scope): Checked[Declarations] =
    val key =
      scope.names.get(file.key.text).filter(kind => scope.domains.get(kind).contains(Domain.Key))
        .toValidNec(file.key.error("V105", s"Declare 'key ${file.key.text}' for this process."))
    val expanded = file.states.map(state => state.copy(fields = file.fixed ++ state.fields))
    (key, variants(expanded, scope.names)).mapN(scope.schema).andThen: schema =>
      val fixed = file.fixed.traverse: declaration =>
        val name = declaration.name
        val bound = file.start.input.entries.exists(binding =>
          binding.field.text == name.text && binding.value.text == name.text
        )
        Validated.condNec(
          bound,
          Field(name.text, scope.names(declaration.kind.text)),
          name.error(
            "V144",
            s"Bind fixed field '${name.text}' by name on ${file.start.input.name.text}."
          )
        )
      val policies = Policy.resolve(file.policies, schema, scope.names)
      (fixed, policies).mapN((fields, rules) => Declarations(schema, scope.sources, fields, rules))

  private def process(file: Source.File, declarations: Declarations): Checked[Process] =
    val schema = declarations.schema
    val resolver = new Resolver(
      schema,
      file.fixed.map(_.name),
      declarations.policies.map(p => p.name -> p).toMap
    )
    val start              = resolver.handler(None, file.start)
    val handlers           = file.blocks.flatTraverse(resolver.block)
    val rules              = (start, handlers).mapN((first, rest) => first :: rest)
    val (journals, traces) = file.examples.partition(_.trace.posts.nonEmpty)
    val examples = unique(file.examples.map(_.name)) *> traces.traverse: example =>
      Scenario.resolve(schema, Some(example.name), example.trace)
    val duties = Commitment.resolve(file.commitments, schema).andThen: commitments =>
      file.journal.traverse(JournalPolicy.resolve(_, schema, commitments)).andThen: policy =>
        val stable = policy.traverse_ : journal =>
          file.fixed.zip(declarations.fixed).traverse_ : (declaration, field) =>
            Validated.condNec(
              field != journal.left && field != journal.total,
              (),
              declaration.name.error(
                "V145",
                s"The journal can change '${field.name}'.",
                "Remove fixed and keep the field in each state that needs it."
              )
            )
        val histories = journals.traverse(example =>
          Ledger.resolve(schema, policy, Some(example.name), example.trace.posts)
        )
        (stable *> histories).map(rows => Obligations(commitments, policy, rows))
    (rules, examples, duties).mapN((resolvedRules, cases, obligations) =>
      Process(declarations, resolvedRules, cases, obligations)
    )

  private[vow] def header(edition: Name, version: Name): Checked[Int] =
    val supported = Validated.condNec(
      edition.text == "1",
      (),
      edition.error("V002", "Only edition 1 is supported.")
    )
    val revision = number(version).andThen: v =>
      Validated.condNec(v > 0, v, version.error("V003", "A module version must be positive."))
    supported *> revision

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
        (unique(members) *> length.traverse(number)).andThen: size =>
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
      val fields = v.fields.toVector.traverse: field =>
        val kind = field.kind
        names.get(kind.text).map(Field(field.name.text, _)).toValidNec(
          kind.error(
            "V104",
            s"Unknown type '${kind.text}'.",
            suggestion(kind.text, names.keySet, "Declare the type locally or import it by name.")
          )
        )
      unique(v.fields.map(_.name)) *> fields.map(resolved => Shape(v.name.text, resolved))
    unique(vs.map(_.name)) *> vs.traverse(shape)

  final private[vow] class Resolver(
      private[vow] val layout: Schema,
      fixed: List[Name] = Nil,
      private[vow] val policies: Map[String, Policy] = Map.empty
  ):
    private def withFixed[A](
        pattern: Source.Pattern[A],
        reference: Name => A
    ): Checked[Source.Pattern[A]] =
      val repeated = pattern.entries.map(_.field).find(n => fixed.exists(_.text == n.text))
      repeated match
        case Some(field) =>
          field.error(
            "V146",
            s"'${field.text}' is fixed for the whole case.",
            "Leave it out of state patterns and moves. It is carried forward automatically."
          ).invalidNec
        case None =>
          pattern.copy(entries =
            fixed.map(name => Source.Binding(name, reference(name))) ++ pattern.entries
          ).validNec

    private[vow] def matchFields[A](
        pattern: Source.Pattern[A],
        options: List[Shape],
        kind: String
    ): Checked[Matched[A]] =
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
        val supplied = pattern.entries.iterator.map(entry => entry.field.text -> entry.value).toMap
        val expected = shape.fields.map(_.name)
        val missing  = expected.filterNot(supplied.contains)
        val extra    = pattern.entries.map(_.field).filterNot(n => expected.contains(n.text))
        val mismatch = Validated.condNec(
          missing.isEmpty && extra.isEmpty,
          (),
          name.error(
            "V107",
            s"Wrong fields for ${name.text}.",
            s"Expected (${expected.mkString(", ")}), got (${pattern.entries.map(_.field.text).mkString(", ")})."
          )
        )
        (unique(pattern.entries.map(_.field)) *> mismatch).map: _ =>
          Matched(shape, expected.map(supplied))

    def block(b: Source.Block): Checked[List[Rule]] =
      val patterns = b.state :: b.peers
      val shapes =
        patterns.traverse(p =>
          withFixed(p, identity[Name]).andThen(matchFields(_, layout.states, "state"))
        )
      (unique(patterns.map(_.name)) *> shapes).andThen: rows =>
        def signature(row: Matched[Name]) =
          row.shape.fields.zip(row.arguments.map(_.text)).toMap
        val compatible = rows.map(signature).distinct.size == 1
        if !compatible then
          b.state.name.error("V147", "Shared states must bind the same fields and types.").invalidNec
        else
          rows.flatTraverse: row =>
            val ordinary = b.handlers.traverse(input => handler(Some(row), input))
            val grouped  = b.decisions.flatTraverse(d => DecisionRules.resolve(this, row, d))
            (ordinary, grouped).mapN((a, b) => (a ++ b).sortBy(r => (r.at.line, r.at.column)))

    def handler(state: Option[Matched[Name]], h: Source.Handler): Checked[Rule] =
      matchFields(h.input, layout.inputs, "source event").andThen: event =>
        val route = Route(state.map(_.shape), event.shape)
        val names = state.fold(Vector.empty[Name])(_.arguments) ++ event.arguments
        bind(names, route.fields).andThen: env =>
          val tests = h.tests.traverse(test(_, env))
          val main  = action(h.result, env)
          val other = h.alternative.traverse(action(_, env))
          (tests, main, other).mapN: (guards, result, alternative) =>
            Rule(
              h.input.name.at,
              route,
              guards,
              result,
              alternative,
              h.expectation,
              names.map(_.text)
            )

    private[vow] def bind(names: Vector[Name], fields: Vector[Field]): Checked[Environment] =
      unique(names.toList).map: _ =>
        names.zip(fields).zipWithIndex.map { case ((n, f), i) =>
          n.text -> Slot(i, f.kind)
        }.toMap

    def mapping(
        rule: Source.Mapping,
        prior: List[Shape],
        current: List[Shape],
        previous: Schema
    ): Checked[(Shape, Construct)] =
      val role = rule.group.label
      matchFields(rule.before, prior, s"old $role").andThen: source =>
        bind(source.arguments, source.shape.fields).andThen: env =>
          construct(rule.after, current, s"new $role", env, Some(previous)).map(source.shape -> _)

    private def construct(
        p: Source.Value,
        options: List[Shape],
        role: String,
        env: Environment,
        previous: Option[Schema] = None
    ): Checked[Construct] =
      matchFields(p, options, role).andThen: target =>
        val values = target.arguments.zip(target.shape.fields).traverse: (arg, f) =>
          arg match
            case Source.Expression.Value(name) => atom(name, f.kind, env)
            case Source.Expression.Select(condition, yes, no) =>
              val source = previous.fold(this)(new Resolver(_))
              (source.test(condition, env), atom(yes, f.kind, env), atom(no, f.kind, env)).mapN(
                Atom.Select.apply
              )
            case Source.Expression.Calculate(a, op, b) =>
              val operator = Arithmetic.values.find(_.symbol == op.text)
              (layout.domains(f.kind), operator) match
                case (Domain.Range(low, high, scale), Some(checked))
                    if scale == 0 || checked != Arithmetic.Multiply =>
                  (atom(a, f.kind, env), atom(b, f.kind, env)).mapN: (left, right) =>
                    Atom.Calculate(f.kind, left, checked, right, low, high)
                case _ => op.error(
                    "V136",
                    "Use + or - on an integer or decimal, or * on an integer."
                  ).invalidNec
        values.map(Construct(target.shape, _))

    private[vow] def action(a: Source.Action, env: Environment): Checked[Action] =
      a match
        case Source.Action.Reject(reason) => Action.Reject(reason.text).validNec
        case Source.Action.Move(state, requests) =>
          (
            withFixed(state, Source.Expression.Value.apply).andThen(construct(
              _,
              layout.states,
              "state",
              env
            )),
            requests.traverse(construct(_, layout.requests, "sink request", env))
          ).mapN(Action.Move.apply)

    private[vow] def test(t: Source.Test, env: Environment): Checked[Test] =
      val inferred = env.get(t.left.text).orElse(env.get(t.right.text)).map(_.kind)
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
        case Some(Slot(index, actual)) =>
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
