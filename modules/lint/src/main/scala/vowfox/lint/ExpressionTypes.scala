package vowfox.lint

import vowfox.ir.Builtins
import vowfox.ir.PrettyPrint
import vowfox.ir.RelationClosure
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.lint.ValueType.Integer
import vowfox.lint.ValueType.Interval
import vowfox.lint.ValueType.MapOf
import vowfox.lint.ValueType.Named
import vowfox.lint.ValueType.Optional
import vowfox.lint.ValueType.Present
import vowfox.lint.ValueType.Real
import vowfox.lint.ValueType.SeqOf
import vowfox.lint.ValueType.SetOf
import vowfox.lint.ValueType.Text
import vowfox.lint.ValueType.Timestamp
import vowfox.lint.ValueType.Truth
import vowfox.lint.ValueType.Unknown

final private[lint] class ExpressionTypes(
    types: TypeDeclarations,
    report: (String, Option[span_t]) => Unit
):
  private def error(e: expr, message: String): ValueType =
    report(message, spanOf(e))
    Unknown

  def check(e: expr, scope: TypeScope, expected: ValueType, context: String): Unit =
    val actual = infer(e, scope)
    expect(e, actual, expected, context)

  private def expect(e: expr, actual: ValueType, expected: ValueType, context: String): Unit =
    if !expected.accepts(actual) then
      report(s"$context expects ${expected.show}, found ${actual.show}", spanOf(e))

  private def infer(e: expr, scope: TypeScope): ValueType =
    expression(e, scope) match
      case Optional(t) if scope.present.contains(stripSpans(e)) => Present(t)
      case t                                                    => t

  private def expression(e: expr, scope: TypeScope): ValueType = e match
    case BoolLitF(_, _)       => Truth
    case IntLitF(_, _)        => Integer
    case FloatLitF(_, _)      => Real
    case StringLitF(_, _)     => Text
    case NoneLitF(_)          => Optional(Unknown)
    case SomeWrapF(x, _)      => Optional(infer(x, scope).value)
    case IdentifierF(name, _) => identifier(e, name, scope)
    case EnumAccessF(IdentifierF(name, _), v, _) if types.enums.get(name).exists(_.contains(v)) =>
      Named(name)
    case EnumAccessF(_, _, _) => error(e, s"unknown enum variant '${PrettyPrint.expr(e)}'")
    case MatchesF(x, _, _) =>
      check(x, scope, Text, "matches")
      Truth
    case BinaryOpF(op, l, r, _) =>
      val left = infer(l, scope)
      val rightScope = op match
        case BAnd() | BImplies() => scope.assuming(l, true)
        case BOr()               => scope.assuming(l, false)
        case _                   => scope
      val right = infer(r, rightScope)
      operator(e, List(left, right), binOpName(op)):
        OperatorTypes.binary(op, left, right).orElse:
          op match
            case BEq() if projectsRange(l, right, scope) || projectsRange(r, left, scope) =>
              Some(Truth)
            case _ => None
    case UnaryOpF(op, x, _) =>
      val arg = infer(x, scope).value
      operator(e, List(arg), PrettyPrint.expr(e))(OperatorTypes.unary(op, arg))
    case IfF(c, yes, no, _) =>
      check(c, scope, Truth, "if condition")
      val a = infer(yes, scope.assuming(c, true))
      val b = infer(no, scope.assuming(c, false))
      a.join(b).getOrElse(error(no, s"if branches disagree, found ${a.show} and ${b.show}"))
    case LetF(n, v, body, _) => infer(body, scope.bind(n, infer(v, scope)))
    case QuantifierF(_, bindings, body, _) =>
      val local = bindings.foldLeft(scope): (current, b) =>
        val domain = qbdCollection(b)
        val t      = if quantBindingIsIn(b) then element(domain, current) else typeDomain(domain)
        current.bind(qbdVar(b), t)
      check(body, local, Truth, "quantifier body")
      Truth
    case TheF(n, domain, body, _) =>
      val t = element(domain, scope)
      check(body, scope.bind(n, t), Truth, "the condition")
      t
    case SetComprehensionF(n, domain, body, _) =>
      val t = element(domain, scope)
      check(body, scope.bind(n, t), Truth, "set filter")
      SetOf(t)
    case SetLiteralF(xs, _) => SetOf(common(xs, scope))
    case SeqLiteralF(xs, _) => SeqOf(common(xs, scope))
    case MapLiteralF(entries, _) =>
      MapOf(common(entries.map(mpeKey), scope), common(entries.map(mpeValue), scope))
    case IndexF(base, key, _) =>
      val target = infer(base, scope).value
      val actual = infer(key, scope)
      target match
        case MapOf(k, v) =>
          expect(key, actual, k, "map key")
          v
        case SeqOf(item) =>
          expect(key, actual, Integer, "sequence index")
          item
        case Unknown => Unknown
        case _       => error(base, s"cannot index ${target.show}")
    case FieldAccessF(base, name, sp) => field(infer(base, scope).value, name, sp)
    case ConstructorF(n, fields, _)   => record(e, Named(n), fields, scope)
    case WithF(base, fields, _)       => record(e, infer(base, scope).value, fields, scope)
    case CallF(callee, args, _)       => call(e, callee, args, scope)
    case LambdaF(_, _, _)             => error(e, "lambda needs a collection argument to sum")
    case PrimeF(x, _)                 => stateReference(e, x, scope, before = false)
    case PreF(x, _)                   => stateReference(e, x, scope, before = true)

  private def operator(
      e: expr,
      args: List[ValueType],
      name: String
  )(result: => Option[ValueType]): ValueType =
    typeMismatchAt(e) match
      case Some((kind, _))                => error(e, TypeMismatch.render(kind))
      case None if args.contains(Unknown) => Unknown
      case None =>
        result.getOrElse(error(
          e,
          s"operator '$name' cannot take ${args.map(_.show).mkString(" and ")}"
        ))

  private def identifier(e: expr, name: String, scope: TypeScope): ValueType =
    if scope.outputs(name) && !scope.postcondition then
      error(e, s"output '$name' is only available in ensures")
    else
      scope.bindings.get(name).orElse(types.states.get(name)).getOrElse:
        types.variants.get(name) match
          case Some(owner :: Nil)                                             => Named(owner)
          case Some(_)                                                        => error(e, s"ambiguous enum variant '$name', qualify it with the enum name")
          case _ if types.fields.contains(name) || types.enums.contains(name) => SetOf(Named(name))
          case _ if types.aliases.contains(name)                              => SetOf(types.aliases(name))
          case _ if Builtins.primitiveTypes(name)                             => error(e, s"'$name' is a type, not a value")
          case _ if types.signatures.contains(name) || Builtins.names(name) =>
            error(e, s"'$name' requires a call")
          case _ => Unknown // L02 reports unbound names.

  private def stateReference(e: expr, x: expr, scope: TypeScope, before: Boolean): ValueType =
    val label = if before then "pre" else "prime"
    if !scope.postcondition then error(e, s"$label is only available in ensures")
    else if hasPrePrime(x) then error(e, "cannot nest pre and prime")
    else if !free_vars(x).exists(n => types.states.contains(n) && !scope.bindings.contains(n)) then
      error(e, s"$label expects an expression that reads a state field")
    else if before then infer(x, scope.copy(postcondition = false))
    else
      // An old-state presence check cannot justify reading a post-state option.
      val stable = scope.present.filterNot(p => free_vars(p).exists(types.states.contains))
      infer(x, scope.copy(present = stable))

  private def typeDomain(e: expr): ValueType = e match
    case IdentifierF(n, _) =>
      types.domain(n).getOrElse(error(e, s"expected a type after ':', found '$n'"))
    case _ => error(e, "expected a type after ':'")

  private def element(domain: expr, scope: TypeScope): ValueType =
    val t = infer(domain, scope)
    OperatorTypes.element(t).getOrElse(error(domain, s"expected a collection, found ${t.show}"))

  // A tautological comprehension equated with a set of values selects the relation's range.
  private def projectsRange(e: expr, target: ValueType, scope: TypeScope): Boolean = e match
    case SetComprehensionF(_, IdentifierF(n, _), BoolLitF(true, _), _)
        if !scope.bindings.contains(n) =>
      types.states.get(n).exists:
        case MapOf(_, v) => target == SetOf(v)
        case _           => false
    case _ => false

  private def common(xs: List[expr], scope: TypeScope): ValueType =
    xs.foldLeft[ValueType](Unknown): (prev, x) =>
      val next = infer(x, scope)
      prev.join(next).getOrElse:
        report(s"expected ${prev.show} in collection, found ${next.show}", spanOf(x))
        prev

  private def field(t: ValueType, name: String, span: Option[span_t]): ValueType = t match
    case Unknown => Unknown
    case _ =>
      types.entityFields(t).flatMap(_.get(name)).getOrElse:
        report(s"${t.show} has no field '$name'", span)
        Unknown

  private def record(
      e: expr,
      t: ValueType,
      fields: List[field_assign],
      scope: TypeScope
  ): ValueType =
    types.entityFields(t) match
      case None if t == Unknown => Unknown
      case None                 => error(e, s"expected an entity, found ${t.show}")
      case Some(schema) =>
        val assigned = fields.foldLeft(Set.empty[String]): (seen, f) =>
          val name = fasName(f)
          if seen(name) then report(s"duplicate assignment to '${t.show}.$name'", fasSpan(f))
          check(fasValue(f), scope, field(t, name, fasSpan(f)), s"field '$name'")
          seen + name
        e match
          case ConstructorF(n, _, sp) =>
            val missing = (schema.keySet -- assigned).toList.sorted
            if missing.nonEmpty then report(s"incomplete $n, missing ${missing.mkString(", ")}", sp)
          case _ => ()
        t

  private def call(e: expr, callee: expr, args: List[expr], scope: TypeScope): ValueType =
    def checkArity(n: String, arity: Int)(result: => ValueType): ValueType =
      if args.length == arity then result
      else
        args.foreach(infer(_, scope))
        val noun = if arity == 1 then "argument" else "arguments"
        error(e, s"'$n' expects $arity $noun, found ${args.length}")

    callee match
      case IdentifierF(RelationClosure.name, _) if !scope.shadows(RelationClosure.name) =>
        checkArity(RelationClosure.name, 2):
          args match
            case List(IdentifierF(field, _), source)
                if types.graphs.contains(field) && !scope.shadows(field) =>
              val node = Named(types.graphs(field))
              check(source, scope, node, "closure start")
              SetOf(node)
            case _ => error(
                e,
                "closure expects a state relation between entities of the same type and a starting entity"
              )
      case IdentifierF(n, _) if types.signatures.contains(n) && !scope.shadows(n) =>
        val sig = types.signatures(n)
        checkArity(n, sig.params.length):
          args.zip(sig.params).foreach: (arg, param) =>
            check(arg, scope, param._2, s"argument '${param._1}' of '$n'")
          sig.result
      case IdentifierF(n, _) if Builtins.names(n) && !scope.shadows(n) =>
        checkArity(n, Builtins.byName(n).arity)(builtin(e, n, args, scope))
      case _ =>
        val t = infer(callee, scope)
        args.foreach(infer(_, scope))
        if t == Unknown then Unknown else error(callee, s"cannot call ${t.show}")

  private def builtin(e: expr, n: String, args: List[expr], scope: TypeScope): ValueType =
    args match
      case Nil if n == Builtins.Now.name => Timestamp
      case List(xs, fn) if n == Builtins.Sum.name =>
        val item = element(xs, scope)
        val result = fn match
          case LambdaF(p, body, _) => infer(body, scope.bind(p, item))
          case IdentifierF(name, _) if types.signatures.contains(name) && !scope.shadows(name) =>
            val sig = types.signatures(name)
            sig.params match
              case List((_, t)) =>
                expect(fn, item, t, s"parameter of '$name'")
                sig.result
              case _ => error(fn, "sum expects a unary function")
          case _ => error(fn, "sum expects a lambda or unary function")
        if result == Unknown || result.numeric then result.value
        else error(fn, s"sum expects numeric results, found ${result.show}")
      case List(arg) =>
        val t = infer(arg, scope).value
        n match
          case Builtins.Hash.name                                                   => Text
          case Builtins.Len.name if t == Text || OperatorTypes.element(t).isDefined => Integer
          case Builtins.Abs.name if t.numeric                                       => t
          case Builtins.Days.name | Builtins.Hours.name | Builtins.Minutes.name | Builtins.Seconds.name
              if t.numeric => Interval
          case Builtins.Dom.name | Builtins.Ran.name => t match
              case MapOf(k, v) => SetOf(if n == Builtins.Dom.name then k else v)
              case Unknown     => Unknown
              case _           => error(arg, s"'$n' expects a map or relation, found ${t.show}")
          case Builtins.Min.name | Builtins.Max.name =>
            OperatorTypes.element(t).filter(x => x.ordered || x == Unknown)
              .getOrElse(error(arg, s"'$n' expects an ordered collection, found ${t.show}"))
          case _ if t == Unknown => Unknown
          case _                 => error(arg, s"'$n' cannot take ${t.show}")
      case _ => error(e, s"unknown signature for '$n'")
