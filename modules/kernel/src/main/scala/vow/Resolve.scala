package vow

import cats.data.Validated
import cats.data.ValidatedNec
import cats.syntax.all.*

object Resolve:
  private[vow] type Checked[A] = ValidatedNec[Problem, A]
  private type Environment     = Map[String, (Int, String)]

  def apply(file: Source.File): Either[List[Problem], Plan] =
    val edition = Validated.condNec(
      file.edition.text == "1",
      (),
      file.edition.error("V002", "Only edition 1 is supported.")
    )
    val version = number(file.version).andThen: v =>
      Validated.condNec(v > 0, v, file.version.error("V003", "A module version must be positive."))
    val declarations = (
      unique(file.domains.map(_.name)),
      unique(file.ports.map(_.name)),
      file.domains.traverse(domain)
    ).mapN((_, _, pairs) => pairs.toMap)
    val compiled = declarations.andThen(ds => schema(file, ds)).andThen: layout =>
      val resolver = new Resolver(layout)
      val first    = resolver.handler(None, file.start)
      val later    = file.blocks.traverse(resolver.block)
      val examples =
        file.examples.traverse((name, trace) => Scenario.resolve(layout, Some(name), trace))
      (first, later, unique(file.examples.map(_._1)), examples).mapN: (start, rest, _, cases) =>
        (layout, start :: rest.flatten, cases)
    (edition, version, compiled).mapN { case (_, v, (layout, rules, scenarios)) =>
      val sources = file.ports.filter(_.input).flatMap(p =>
        p.variants.map(s => (p.name.text + "." + s.name.text) -> s.name)
      ).toMap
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
        file.digest
      )
    }.toEither.leftMap(_.toChain.toList)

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

  private def domain(d: Source.Domain): Checked[(String, Domain)] =
    val kind = d.limits match
      case None => Domain.Key.validNec[Problem]
      case Some((lo, hi)) =>
        (number(lo), number(hi)).tupled.andThen: (low, high) =>
          Validated.condNec(
            low <= high,
            Domain.Range(low, high),
            lo.error("V103", s"Empty range $low..$high.")
          )
    kind.map(d.name.text -> _)

  private def schema(file: Source.File, domains: Map[String, Domain]): Checked[Schema] =
    def shape(v: Source.Variant): Checked[Shape] =
      val fields = v.fields.traverse: (field, kind) =>
        Validated.condNec(
          domains.contains(kind.text),
          Field(field.text, kind.text),
          kind.error(
            "V104",
            s"Unknown type '${kind.text}'.",
            "Declare a key or a bounded integer type."
          )
        )
      (unique(v.fields.map(_._1)), fields).mapN((_, fs) => Shape(v.name.text, fs.toVector))

    def variants(vs: List[Source.Variant]): Checked[List[Shape]] =
      (unique(vs.map(_.name)), vs.traverse(shape)).mapN((_, ss) => ss)

    def channels(input: Boolean): Checked[List[Shape]] =
      file.ports.filter(_.input == input).traverse { port =>
        variants(port.variants).map(_.map(s => s.copy(name = port.name.text + "." + s.name)))
      }.map(_.flatten)

    val key = Validated.condNec(
      domains.get(file.key.text).contains(Domain.Key),
      file.key.text,
      file.key.error("V105", s"Declare 'key ${file.key.text}' for this process.")
    )
    (key, variants(file.states), channels(true), channels(false)).mapN(Schema(_, domains, _, _, _))

  final private[vow] class Resolver(layout: Schema):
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
          "Available: " + options.map(_.name).mkString(", ")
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
      matchFields(b.state, layout.states, "state").andThen: state =>
        b.handlers.traverse(handler(Some(state), _))

    def handler(state: Option[(Shape, Vector[Name])], h: Source.Handler): Checked[Rule] =
      matchFields(h.input, layout.inputs, "source event").andThen: (event, bound) =>
        val route = Route(state.map(_._1), event)
        val names = state.toVector.flatMap(_._2) ++ bound
        bind(names, route.fields).andThen: env =>
          val tests = h.tests.traverse(test(_, env))
          val main  = action(h.result, env)
          val other = h.alternative.traverse(action(_, env))
          (tests, main, other).mapN(Rule(h.input.name.at, route, _, _, _, h.expectation))

    private def bind(names: Vector[Name], fields: Vector[Field]): Checked[Environment] =
      unique(names.toList).map: _ =>
        names.zip(fields).zipWithIndex.map { case ((n, f), i) =>
          n.text -> (i, f.kind)
        }.toMap

    def mapping(
        rule: Source.Mapping,
        prior: List[Shape],
        current: List[Shape]
    ): Checked[(Shape, Construct)] =
      val role = rule.group.label
      matchFields(rule.before, prior, s"old $role").andThen: (shape, names) =>
        bind(names, shape.fields).andThen: env =>
          construct(rule.after, current, s"new $role", env).map(shape -> _)

    private def construct(
        p: Source.Pattern,
        options: List[Shape],
        role: String,
        env: Environment
    ): Checked[Construct] =
      matchFields(p, options, role).andThen: (shape, args) =>
        args.zip(shape.fields).traverse((arg, f) => atom(arg, f.kind, env)).map(Construct(shape, _))

    private def action(a: Source.Action, env: Environment): Checked[Action] =
      a match
        case Source.Action.Reject(reason) => Action.Reject(reason.text).validNec
        case Source.Action.Move(state, requests) =>
          (
            construct(state, layout.states, "state", env),
            requests.traverse(construct(_, layout.requests, "sink request", env))
          ).mapN(Action.Move.apply)

    private def test(t: Source.Test, env: Environment): Checked[Test] =
      val inferred = env.get(t.left.text).orElse(env.get(t.right.text)).map(_._2)
      val op       = Comparison.values.find(_.symbol == t.op.text)
      (inferred, op) match
        case (Some(kind), Some(compare)) =>
          val canOrder =
            compare == Comparison.Eq || compare == Comparison.Ne || !layout.domains.get(
              kind
            ).contains(Domain.Key)
          val allowed = Validated.condNec(
            canOrder,
            compare,
            t.op.error("V108", s"Key $kind supports only == and !=.")
          )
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
        case None if n.text.headOption.exists(_.isDigit) =>
          literal(n, expected).map(Atom.Number.apply)
        case _ => n.error(
            "V113",
            s"Unknown field '${n.text}'.",
            "Bound here: " + env.keys.toList.sorted.mkString(", ")
          ).invalidNec

    private[vow] def literal(n: Name, expected: String): Checked[Int] =
      number(n).andThen: value =>
        layout.domains.get(expected) match
          case Some(Domain.Range(lo, hi)) =>
            Validated.condNec(
              lo <= value && value <= hi,
              value,
              n.error("V111", s"$value is outside $expected ($lo..$hi).")
            )
          case _ => n.error("V112", s"A number cannot provide a $expected key.").invalidNec
