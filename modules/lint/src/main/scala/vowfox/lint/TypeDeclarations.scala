package vowfox.lint

import vowfox.ir.Builtins
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.ir.idx
import vowfox.lint.ValueType.MapOf
import vowfox.lint.ValueType.Named
import vowfox.lint.ValueType.Optional
import vowfox.lint.ValueType.SeqOf
import vowfox.lint.ValueType.SetOf
import vowfox.lint.ValueType.Truth
import vowfox.lint.ValueType.Unknown

import scala.collection.mutable

final private[lint] case class Signature(params: List[(String, ValueType)], result: ValueType)

final private[lint] class TypeDeclarations(
    ir: service_ir,
    report: (String, Option[span_t]) => Unit
):
  private val index    = ir.idx
  private val resolved = mutable.Map.empty[String, ValueType]

  private def resolve(t: type_expr, trail: Set[String] = Set.empty): ValueType = t match
    case NamedTypeF(n, sp) if trail(n) =>
      report(s"cyclic type alias '$n'", sp)
      Unknown
    case NamedTypeF(n, sp) =>
      index.aliasByName.get(n) match
        case Some(a)                => resolved.getOrElseUpdate(n, resolve(talType(a), trail + n))
        case None if n == "Boolean" => Truth
        case None if Builtins.primitiveTypes(n) || index.entityNames(n) || index.enumNames(n) =>
          Named(n)
        case None =>
          report(s"unknown type '$n'", sp)
          Unknown
    case SeqTypeF(el, _)    => SeqOf(resolve(el, trail))
    case SetTypeF(el, _)    => SetOf(resolve(el, trail))
    case OptionTypeF(el, _) => Optional(resolve(el, trail))
    case MapTypeF(k, v, _)  => MapOf(resolve(k, trail), resolve(v, trail))
    case RelationTypeF(from, mult, to, _) =>
      val target = resolve(to, trail)
      val result = mult match
        case MultOne() | MultLone() => target
        case MultSome() | MultSet() => SetOf(target)
      MapOf(resolve(from, trail), result)

  def params(ps: List[param_decl]): List[(String, ValueType)] =
    ps.map(p => prmName(p) -> resolve(prmType(p)))

  val aliases =
    index.aliases.map(a => talName(a) -> resolve(NamedTypeF(talName(a), talSpan(a)))).toMap
  val states = irStateFields(ir).map(s => stfName(s) -> resolve(stfType(s))).toMap
  val fields = index.entities.map: e =>
    entName(e) -> entFields(e).map(f => fldName(f) -> resolve(fldType(f))).toMap
  .toMap

  val enums    = index.enums.map(e => enmName(e) -> enmVariants(e)).toMap
  val variants = index.enums.flatMap(e => enmVariants(e).map(_ -> enmName(e))).groupMap(_._1)(_._2)
  val signatures = (svcFunctions(ir).map(f =>
    fncName(f) -> Signature(params(fncParams(f)), resolve(fncRetType(f)))
  ) ++
    svcPredicates(ir).map(p => prdName(p) -> Signature(params(prdParams(p)), Truth))).toMap

  def entityFields(t: ValueType): Option[Map[String, ValueType]] = t match
    case Named(n) => fields.get(n)
    case _        => None

  def entityScope(name: String): TypeScope =
    TypeScope(fields.getOrElse(name, Map.empty).updated("self", Named(name)))
