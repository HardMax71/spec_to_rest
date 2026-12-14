package vowfox.testgen

import cats.data.NonEmptyList
import cats.syntax.all.*
import vowfox.codegen.AdminModel
import vowfox.codegen.AdminModel.SeedBinding
import vowfox.ir.generated.VowfoxGenerated.*

final private[testgen] case class SeedPlan(
    rows: List[SeedBinding],
    assignments: Map[SeedPlan.Slot, expr],
    checks: List[expr]
)

private[testgen] object SeedPlan:
  private given CanEqual[expr, expr] = CanEqual.derived

  enum Slot derives CanEqual:
    case Input(name: String)
    case Field(state: String, input: String, name: String)

  private type Choices = NonEmptyList[expr]
  private type Facts   = List[(Slot, Choices)]
  private type Domains = Map[Slot, Choices]

  private def constrain(known: Domains, facts: Facts): Either[String, Domains] =
    facts.foldLeftM(known):
      case (acc, (slot, values)) =>
        val allowed = acc.get(slot).fold(values.toList)(existing =>
          existing.toList.filter(value => values.toList.contains(value))
        )
        NonEmptyList.fromList(allowed).toRight(
          s"infeasible precondition, conflicting values for $slot"
        )
          .map(v => acc.updated(slot, v))

  def derive(
      op: operation_decl,
      ir: ServiceIRFull,
      reject: Option[expr] = None
  ): Either[String, SeedPlan] =
    val rows     = AdminModel.seedBindings(op, ir)
    val terms    = flattenAndAll(operRequires(op))
    val retained = terms.filterNot(term => reject.exists(r => stripSpans(term) == stripSpans(r)))
    val checks   = retained ++ reject.map(r => UnaryOpF(UNot(), r, None))
    val slots    = operInputs(op).map(prmName).toSet
    val distinct = rows.map(_.input).distinct.size == rows.size
    val solver   = Solver(rows, slots, ir)
    for
      _ <- Either.cond(
             rows.nonEmpty,
             (),
             "unsupported state-dependent precondition, no entity key membership"
           )
      _ <- Either.cond(distinct, (), "unsupported fixture, repeated key input")
      _ <- Either.cond(
             reject.forall(r => terms.exists(t => stripSpans(t) == stripSpans(r))),
             (),
             "unsupported guard, no independent requirement"
           )
      facts    <- retained.traverse(solver.solve(_))
      known    <- constrain(Map.empty, facts.flatten)
      rejected <- reject.toList.traverse(r => solver.solve(r, positive = false, known = known))
      allowed  <- constrain(known, rejected.flatten)
    yield SeedPlan(rows, allowed.view.mapValues(_.head).toMap, checks)

  private class Solver(
      rows: List[SeedBinding],
      inputs: Set[String],
      ir: ServiceIRFull
  ):
    private val members = svcEnums(ir).flatMap(enmVariants).toSet
    private val keys    = rows.map(_.input).toSet

    private def slot(e: expr): Option[Slot] = e match
      case IdentifierF(n, _) if inputs(n) && !keys(n) => Some(Slot.Input(n))
      case FieldAccessF(IndexF(IdentifierF(s, _), IdentifierF(k, _), _), f, _) =>
        rows.find(r =>
          r.state == s && r.input == k && r.key != f &&
            entFields(r.entity).exists(d => fldName(d) == f)
        ).map(_ => Slot.Field(s, k, f))
      case _ => None

    private def literal(e: expr, positive: Boolean): Option[expr] = e match
      case BoolLitF(v, _)                                            => Some(BoolLitF(v == positive, None))
      case _: IntLitF | _: StringLitF if positive                    => Some(e)
      case EnumAccessF(_, m, _) if positive                          => Some(IdentifierF(m, None))
      case IdentifierF(m, _) if positive && members(m) && !inputs(m) => Some(e)
      case _                                                         => None

    private def otherVariants(target: Slot, rhs: expr): Option[Choices] =
      target match
        case Slot.Field(state, input, field) =>
          for
            member   <- literal(rhs, true).collect { case IdentifierF(name, _) => name }
            row      <- rows.find(r => r.state == state && r.input == input)
            decl     <- entFields(row.entity).find(f => fldName(f) == field)
            variants <- enumValuesForField(decl, svcEnums(ir), svcTypeAliases(ir))
            if variants.contains(member)
            others <- NonEmptyList.fromList(variants.filter(v => v != member && !inputs(v)))
          yield others.map(v => IdentifierF(v, None))
        case _ => None

    private def equality(lhs: expr, rhs: expr, positive: Boolean): Option[Facts] =
      for
        target <- slot(lhs)
        value <- literal(rhs, positive).map(v => NonEmptyList.one(stripSpans(v)))
                   .orElse(Option.unless(positive)(otherVariants(target, rhs)).flatten)
      yield List(target -> value)

    def solve(
        e: expr,
        positive: Boolean = true,
        seen: Set[String] = Set.empty,
        known: Domains = Map.empty
    ): Either[String, Facts] =
      val unsupported = s"unsupported fixture for ${TestFormat.prettyOneLine(e)}"
      def consistent(facts: Facts): Either[String, Facts] =
        constrain(known, facts).map(_ => facts)
      e match
        case BoolLitF(v, _) =>
          Either.cond(v == positive, Nil, "infeasible precondition, constant false")
        case UnaryOpF(UNot(), inner, _) => solve(inner, !positive, seen, known)
        case BinaryOpF(BAnd(), l, r, _) if positive =>
          (solve(l, true, seen, known), solve(r, true, seen, known)).mapN(_ ++ _)
        case BinaryOpF(BAnd(), l, r, _) =>
          solve(l, false, seen, known).orElse(solve(r, false, seen, known))
        case BinaryOpF(op @ (BEq() | BNeq()), l, r, _) =>
          val same = op match
            case BEq()  => positive
            case BNeq() => !positive
          equality(l, r, same).orElse(equality(r, l, same)).toRight(unsupported).flatMap(consistent)
        case CallF(IdentifierF(name, _), args, _) if !seen(name) =>
          svcPredicates(ir).find(p => prdName(p) == name && prdParams(p).size == args.size)
            .toRight(unsupported).flatMap: pred =>
              val params = prdParams(pred).map(prmName)
              val body   = prdBody(pred)
              // Keep simultaneous parameter substitution capture-free. The supported
              // fragment contains no binders and predicates are closed over their inputs.
              if !free_vars(body).forall(n => params.contains(n) || members(n)) ||
                allSubexprs(body).exists {
                  case _: QuantifierF | _: LetF | _: LambdaF | _: SetComprehensionF | _: TheF =>
                    true
                  case _ => false
                }
              then Left(unsupported)
              else
                val temps = params.indices.map(i => s"#arg$i").toList
                val renamed = params.zip(temps).foldLeft(body):
                  case (acc, (n, tmp)) => subst(n, IdentifierF(tmp, None), acc)
                val expanded = temps.zip(args).foldLeft(renamed):
                  case (acc, (tmp, arg)) => subst(tmp, arg, acc)
                solve(expanded, positive, seen + name, known)
        case _
            if positive && keyExistencePair(e).exists((k, s) =>
              rows.exists(r => r.input == k && r.state == s)
            ) =>
          Right(Nil)
        case _ =>
          slot(e).map(target => List(target -> NonEmptyList.one[expr](BoolLitF(positive, None))))
            .toRight(unsupported)
            .flatMap(consistent)
