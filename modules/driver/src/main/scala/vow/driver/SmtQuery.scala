package vow.driver

import cats.syntax.all.*
import smtlib.theories.Core
import smtlib.theories.Ints
import smtlib.trees.Commands
import smtlib.trees.CommandsResponses.GetValueResponseSuccess
import smtlib.trees.Terms.Identifier
import smtlib.trees.Terms.QualifiedIdentifier
import smtlib.trees.Terms.SExpr
import smtlib.trees.Terms.SNumeral
import smtlib.trees.Terms.SSymbol
import smtlib.trees.Terms.Term
import vow.Arithmetic
import vow.Atom
import vow.Cell
import vow.Comparison
import vow.DecisionCompiler
import vow.Domain
import vow.Plan
import vow.Route
import vow.Scalar
import vow.Symbolic
import vow.Test
import vow.isabelle.DecisionCore as Compiler

private[driver] object SmtQuery:
  private def reference(name: SSymbol): Term =
    QualifiedIdentifier(Identifier(name))

  private def between(low: BigInt, value: Term, high: BigInt): Term =
    Core.And(Ints.LessEquals(SNumeral(low), value), Ints.LessEquals(value, SNumeral(high)))

  private def disjunction(conditions: List[Term]): Term =
    conditions match
      case Nil        => Core.False()
      case one :: Nil => one
      case many       => Core.Or(many)

  private def series(items: Vector[String], names: Vector[String]): BigInt =
    names.foldLeft(BigInt(0))((rank, name) => rank * items.size + items.indexOf(name) + 1)

  final private case class Variable(name: SSymbol, kind: Domain, width: Int):
    private val low = kind match
      case Domain.Range(minimum, _, _) => BigInt(minimum)
      case _                           => BigInt(0)
    private val high = kind match
      case Domain.Range(_, maximum, _) => BigInt(maximum)
      case Domain.Key | Domain.Instant => BigInt(width - 1)
      case Domain.Choice(members)      => BigInt(members.size - 1)
      case Domain.Series(items, max, _) =>
        (1 to max).foldLeft(BigInt(0))((size, _) => (size + 1) * items.size)

    def minimum: Option[Scalar] =
      decode(low)

    val value = reference(name)
    val declarations: List[Commands.Command] = List(
      Commands.DeclareConst(name, Ints.IntSort()),
      Commands.Assert(between(low, value, high))
    )

    def decode(raw: BigInt): Option[Scalar] =
      Option.when(raw >= low && raw <= high):
        kind match
          case Domain.Range(_, _, _)  => Scalar.Number(raw.toInt)
          case Domain.Key             => Scalar.Key(raw.toInt)
          case Domain.Instant         => Scalar.Moment(raw.toLong)
          case Domain.Choice(members) => Scalar.Member(members(raw.toInt))
          case Domain.Series(items, _, _) =>
            @scala.annotation.tailrec
            def decodeItems(rank: BigInt, rest: List[String]): List[String] =
              if rank == 0 then rest
              else
                val digit = ((rank - 1) % items.size).toInt
                decodeItems((rank - 1) / items.size, items(digit) :: rest)
            Scalar.Items(decodeItems(raw, Nil).toVector)

  final private case class Probe(term: Term, replay: Vector[Scalar] => Boolean)

  final case class Witness(cell: Cell, observations: Vector[Boolean], exclude: Commands.Assert)

  final class Query(plan: Plan, route: Route, purpose: Symbolic.Purpose):
    private val variables = route.fields.zipWithIndex.map: (field, index) =>
      Variable(
        SSymbol(s"x$index"),
        plan.schema.domains(field.kind),
        route.fields.count(_.kind == field.kind)
      )

    private val current = purpose match
      case Symbolic.Purpose.Upgrade(mapping) => mapping.next.schema
      case _                                 => plan.schema

    private def member(kind: String, value: String): Option[Term] =
      val old =
        plan.schema.domains.get(kind).collect { case Domain.Choice(members) => members }.getOrElse(
          Vector.empty
        )
      current.domains.get(kind).collect:
        case Domain.Choice(names) if names.contains(value) =>
          val members = old ++ names.diff(old)
          SNumeral(members.indexOf(value))

    // Existing sequences keep their ordinal when the new alphabet grows.
    // A word containing a new letter cannot equal any old input.
    private def items(kind: String, names: Vector[String]): Option[Term] =
      plan.schema.domains.get(kind) match
        case Some(Domain.Series(old, _, _)) if names.forall(old.contains) =>
          Some(SNumeral(series(old, names)))
        case _ => current.domains.get(kind).collect:
            case Domain.Series(alphabet, _, _) if names.forall(alphabet.contains) =>
              Ints.Neg(SNumeral(series(alphabet, names) + 1))

    private def term(atom: Atom): Option[Term] =
      atom match
        case Atom.Slot(index)         => Some(variables(index).value)
        case Atom.Number(value)       => Some(SNumeral(value))
        case Atom.Member(kind, value) => member(kind, value)
        case Atom.Items(kind, names)  => items(kind, names)
        case Atom.Select(test, yes, no) =>
          (predicate(test), term(yes), term(no)).mapN(Core.ITE.apply)
        case Atom.Calculate(_, left, op, right, _, _) =>
          (term(left), term(right)).mapN: (a, b) =>
            op match
              case Arithmetic.Add      => Ints.Add(a, b)
              case Arithmetic.Subtract => Ints.Sub(a, b)
              case Arithmetic.Multiply => Ints.Mul(a, b)
        case Atom.Call(policy, slots) => term(policy.expression(slots.map(Atom.Slot.apply)))

    private def predicate(test: Test): Option[Term] =
      (term(test.left), term(test.right)).mapN: (a, b) =>
        test.op match
          case Comparison.Eq => Core.Equals(a, b)
          case Comparison.Ne => Core.Not(Core.Equals(a, b))
          case Comparison.Lt => Ints.LessThan(a, b)
          case Comparison.Le => Ints.LessEquals(a, b)
          case Comparison.Gt => Ints.GreaterThan(a, b)
          case Comparison.Ge => Ints.GreaterEquals(a, b)

    private def safe(calc: Atom.Calculate, values: Vector[Scalar]): Boolean =
      calc.read(values) match
        case Scalar.Number(_) => true
        case _                => false

    private def bounds(calc: Atom.Calculate): Option[Term] =
      term(calc).map(between(calc.low, _, calc.high))

    private def comparison(test: Test): Option[Probe] =
      val operands = List(test.left, test.right).collect { case calc: Atom.Calculate => calc }
      for
        checks     <- operands.traverse(bounds)
        expression <- predicate(test)
      yield Probe(
        checks.foldLeft(expression)((result, check) => Core.And(result, check)),
        values => operands.forall(safe(_, values)) && test.matches(values)
      )

    private def conjunction(terms: List[Term]): Term =
      terms match
        case Nil           => Core.True()
        case single :: Nil => single
        case many          => Core.And(many)

    private def guard(group: DecisionCompiler.Guard): Option[Probe] =
      group.conditions.traverse:
        case Compiler.Guard(test) => predicate(test)
        case Compiler.Unless(tests) =>
          tests.traverse(predicate).map(terms => Core.Not(conjunction(terms)))
      .map(terms => Probe(conjunction(terms), group.matches))

    def compile: Option[Problem] =
      val observations = Symbolic.observe(plan, route, purpose)
      val checked = observations.calculations.traverse: calc =>
        bounds(calc).map(expression => Probe(expression, safe(calc, _)))
      val guards = observations.guards.traverse(guard)
      (guards, observations.tests.traverse(comparison), checked).mapN:
        (groups, tests, arithmetic) =>
          new Problem(route, variables, (groups ++ tests ++ arithmetic).toVector)

  final class Problem private[SmtQuery] (
      route: Route,
      variables: Vector[Variable],
      probes: Vector[Probe]
  ):
    private val names   = probes.indices.map(i => SSymbol(s"p$i")).toVector
    private val symbols = variables.map(_.value) ++ names.map(reference)
    // Prefer a small, reproducible example when it gives exactly the solver's answers.
    private lazy val simplest = variables.traverse(_.minimum).map: values =>
      probes.map(_.replay(values)) -> values

    val commands: Vector[Commands.Command] =
      val definitions = names.zip(probes).map: (name, probe) =>
        Commands.DefineFun(Commands.FunDef(name, Nil, Core.BoolSort(), probe.term))
      Vector(
        Commands.SetOption(Commands.PrintSuccess(true)),
        Commands.SetLogic(Commands.QF_NIA())
      ) ++
        variables.flatMap(_.declarations) ++ definitions

    val projection: Option[Commands.GetValue] =
      symbols.headOption.map(first => Commands.GetValue(first, symbols.drop(1)))

    def witness(response: SExpr): Option[Witness] =
      response match
        case GetValueResponseSuccess(pairs) if symbols.equals(pairs.map((key, _) => key)) =>
          val (inputs, results) = pairs.toVector.map((_, value) => value).splitAt(variables.size)
          variables.zip(inputs).traverse:
            case (variable, SNumeral(value)) => variable.decode(value)
            case _                           => None
          .flatMap: values =>
            val observed = probes.map(_.replay(values))
            val matches =
              results.zip(observed).forall((result, holds) => result.equals(Core.BoolConst(holds)))
            Option.when(matches):
              val region = names.map(reference).zip(observed).toList
              val exclude =
                Compiler.exclude_region[Term](term => Core.Not(term), disjunction, region)
              Witness(
                new Cell(
                  route,
                  simplest.collect {
                    case (answers, sample) if answers == observed => sample
                  }.getOrElse(values)
                ),
                observed,
                Commands.Assert(exclude)
              )
        case _ => None
