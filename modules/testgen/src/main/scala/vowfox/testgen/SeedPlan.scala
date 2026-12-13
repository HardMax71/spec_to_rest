package vowfox.testgen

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
    case Field(state: String, name: String)

  private type Facts = List[(Slot, expr)]

  def derive(
      op: operation_decl,
      ir: ServiceIRFull,
      reject: Option[expr] = None
  ): Either[String, SeedPlan] =
    val rows  = AdminModel.seedBindings(op, ir)
    val terms = flattenAndAll(operRequires(op))
    val checks = terms.map: term =>
      if reject.exists(r => stripSpans(term) == stripSpans(r)) then UnaryOpF(UNot(), term, None)
      else term
    val slots = operInputs(op).map(prmName).toSet
    val distinct = rows.map(_.input).distinct.size == rows.size &&
      rows.map(_.entity).distinct.size == rows.size
    val solver = Solver(rows, slots, ir)
    for
      _ <- Either.cond(
             rows.nonEmpty,
             (),
             "unsupported state-dependent precondition, no entity key membership"
           )
      _ <- Either.cond(distinct, (), "unsupported fixture, repeated key input or entity table")
      _ <- Either.cond(
             reject.forall(r => terms.exists(t => stripSpans(t) == stripSpans(r))),
             (),
             "unsupported guard, no independent requirement"
           )
      facts <- checks.traverse(solver.solve(_))
      assignments <- facts.flatten.foldLeftM(Map.empty[Slot, expr]):
                       case (acc, (slot, value)) =>
                         Either.cond(
                           acc.get(slot).forall(v => stripSpans(v) == stripSpans(value)),
                           acc.updated(slot, value),
                           s"infeasible precondition, conflicting values for $slot"
                         )
    yield SeedPlan(rows, assignments, checks)

  private class Solver(rows: List[SeedBinding], inputs: Set[String], ir: ServiceIRFull):
    private val members = svcEnums(ir).flatMap(enmVariants).toSet
    private val keys    = rows.map(_.input).toSet

    private def slot(e: expr): Option[Slot] = e match
      case IdentifierF(n, _) if inputs(n) && !keys(n) => Some(Slot.Input(n))
      case FieldAccessF(IndexF(IdentifierF(s, _), IdentifierF(k, _), _), f, _) =>
        rows.find(r =>
          r.state == s && r.input == k && r.key != f &&
            entFields(r.entity).exists(d => fldName(d) == f)
        ).map(_ => Slot.Field(s, f))
      case _ => None

    private def literal(e: expr, positive: Boolean): Option[expr] = e match
      case BoolLitF(v, _)                                            => Some(BoolLitF(v == positive, None))
      case _: IntLitF | _: StringLitF if positive                    => Some(e)
      case EnumAccessF(_, m, _) if positive                          => Some(IdentifierF(m, None))
      case IdentifierF(m, _) if positive && members(m) && !inputs(m) => Some(e)
      case _                                                         => None

    private def equality(lhs: expr, rhs: expr, positive: Boolean): Option[Facts] =
      for
        target <- slot(lhs)
        value  <- literal(rhs, positive)
      yield List(target -> value)

    def solve(
        e: expr,
        positive: Boolean = true,
        seen: Set[String] = Set.empty
    ): Either[String, Facts] =
      val unsupported = s"unsupported fixture for ${TestFormat.prettyOneLine(e)}"
      e match
        case BoolLitF(v, _) =>
          Either.cond(v == positive, Nil, "infeasible precondition, constant false")
        case UnaryOpF(UNot(), inner, _) => solve(inner, !positive, seen)
        case BinaryOpF(BAnd(), l, r, _) if positive =>
          (solve(l, true, seen), solve(r, true, seen)).mapN(_ ++ _)
        case BinaryOpF(op @ (BEq() | BNeq()), l, r, _) =>
          val same = op match
            case BEq()  => positive
            case BNeq() => !positive
          equality(l, r, same).orElse(equality(r, l, same)).toRight(unsupported)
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
                solve(expanded, positive, seen + name)
        case _
            if positive && keyExistencePair(e).exists((k, s) =>
              rows.exists(r => r.input == k && r.state == s)
            ) =>
          Right(Nil)
        case _ =>
          slot(e).map(target => List(target -> BoolLitF(positive, None))).toRight(unsupported)
