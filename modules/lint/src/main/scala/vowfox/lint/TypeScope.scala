package vowfox.lint

import vowfox.ir.generated.VowfoxGenerated.*

final private[lint] case class TypeScope(
    bindings: Map[String, ValueType] = Map.empty,
    outputs: Set[String] = Set.empty,
    postcondition: Boolean = false,
    present: Set[expr] = Set.empty
):
  def shadows(name: String): Boolean =
    bindings.contains(name) || outputs(name)

  def bind(name: String, t: ValueType): TypeScope =
    copy(
      bindings = bindings.updated(name, t),
      outputs = outputs - name,
      present = present.filterNot(e => free_vars(e).contains(name))
    )

  def assuming(condition: expr, truth: Boolean): TypeScope = condition match
    case UnaryOpF(UNot(), arg, _)            => assuming(arg, !truth)
    case BinaryOpF(BAnd(), l, r, _) if truth => assuming(l, true).assuming(r, true)
    case BinaryOpF(BOr(), l, r, _) if !truth => assuming(l, false).assuming(r, false)
    case BinaryOpF(BNeq(), l, r, _) if truth => nonEmpty(l, r)
    case BinaryOpF(BEq(), l, r, _) if !truth => nonEmpty(l, r)
    case _                                   => this

  private def nonEmpty(left: expr, right: expr): TypeScope = (left, right) match
    case (NoneLitF(_), x) => copy(present = present + stripSpans(x))
    case (x, NoneLitF(_)) => copy(present = present + stripSpans(x))
    case _                => this
