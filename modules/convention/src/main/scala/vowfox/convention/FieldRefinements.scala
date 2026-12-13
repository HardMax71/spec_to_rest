package vowfox.convention

import vowfox.ir.generated.VowfoxGenerated.*

object FieldRefinements:
  enum Comparison(val python: String, val zod: String, val violation: String):
    case Minimum extends Comparison("ge", "gte", "<")
    case Maximum extends Comparison("le", "lte", ">")
    case Above   extends Comparison("gt", "gt", "<=")
    case Below   extends Comparison("lt", "lt", ">=")

  final case class Bound(comparison: Comparison, value: BigDecimal):
    def literal: String =
      value.bigDecimal.toPlainString

  final case class Reduced(
      minLen: Option[BigInt],
      maxLen: Option[BigInt],
      patterns: List[String],
      numeric: List[Bound],
      unsupported: List[expr]
  ):
    def hasStringRules: Boolean =
      minLen.isDefined || maxLen.isDefined || patterns.nonEmpty

  val empty: Reduced = Reduced(None, None, Nil, Nil, Nil)

  def inlineMatchesPredicate(name: String, ir: ServiceIRFull): Option[String] =
    svcPredicates(ir)
      .find(p => prdName(p) == name)
      .filter(pr => prdParams(pr).size == 1)
      .flatMap: pr =>
        matchesIdentityShape(prdBody(pr), prmName(prdParams(pr).head))

  def fullMatch(pattern: String): String =
    if pattern.startsWith("^") && pattern.endsWith("$") && !pattern.contains('|') &&
      !pattern.endsWith("\\$")
    then pattern
    else s"^(?:$pattern)$$"

  def effectiveType(t: type_expr): type_expr = t match
    case OptionTypeF(inner, _) => inner
    case other                 => other

  private def numericBounds(bounds: openapi_bounds): List[Bound] =
    List(
      Comparison.Minimum -> minimumOf(bounds),
      Comparison.Maximum -> maximumOf(bounds),
      Comparison.Above   -> exclusiveMinimumOf(bounds),
      Comparison.Below   -> exclusiveMaximumOf(bounds)
    ).collect:
      case (op, Some(DecimalLit(m, e))) => Bound(op, BigDecimal(m.bigInteger, -e.toInt))

  // Use the same extracted walkers as OpenAPI. Keep every regex separately
  // because the Go and Pydantic engines cannot express lookahead intersections.
  def reduceField(t: type_expr, inlineWhere: Option[expr], ir: ServiceIRFull): Reduced =
    val aliases = svcTypeAliases(ir).map(a => talName(a) -> a)
    val ty      = effectiveType(t)
    val atoms   = (aliasRefinements(ty, aliases) ++ inlineWhere).flatMap(flattenAnd)
    val bounds  = computeFieldBounds(ty, inlineWhere, aliases)
    val rules = atoms.map: atom =>
      val (raw, skips) = walkStringConstraint(atom)
      raw match
        case StringConstraint(_, _, pats, _, _) =>
          val patterns   = pats ++ skips.flatMap(inlineMatchesPredicate(_, ir))
          val atomBounds = applyAtomOpenApi(atom, emptyOpenApiBounds)
          val known = minLengthOf(atomBounds).isDefined || maxLengthOf(atomBounds).isDefined ||
            patterns.nonEmpty || numericBounds(atomBounds).nonEmpty
          (patterns, Option.unless(known)(atom))
    Reduced(
      minLengthOf(bounds),
      maxLengthOf(bounds),
      rules.flatMap(_._1).distinct,
      numericBounds(bounds),
      rules.flatMap(_._2)
    )
