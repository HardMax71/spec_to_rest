package vowfox.lint

import vowfox.ir.Builtins
import vowfox.ir.RelationClosure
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

  def domain(name: String): Option[ValueType] =
    if index.aliasNames(name) then resolved.get(name)
    else if name == "Boolean" then Some(Truth)
    else if Builtins.primitiveTypes(name) || index.entityNames(name) || index.enumNames(name) then
      Some(Named(name))
    else None

  private def resolve(t: type_expr, trail: Set[String] = Set.empty): ValueType = t match
    case NamedTypeF(n, sp) if trail(n) =>
      report(s"cyclic type alias '$n'", sp)
      Unknown
    case NamedTypeF(n, sp) =>
      index.aliasByName.get(n) match
        case Some(a) => resolved.getOrElseUpdate(n, resolve(talType(a), trail + n))
        case None =>
          domain(n).getOrElse:
            report(s"unknown type '$n'", sp)
            Unknown
    case SeqTypeF(el, _)    => SeqOf(resolve(el, trail))
    case SetTypeF(el, _)    => SetOf(resolve(el, trail))
    case OptionTypeF(el, _) => Optional(resolve(el, trail))
    case MapTypeF(k, v, _)  => MapOf(resolve(k, trail), resolve(v, trail))
    case RelationTypeF(from, mult, to, sp) =>
      val source = resolve(from, trail)
      val target = resolve(to, trail)
      (source, target) match
        case (Optional(_), _) | (_, Optional(_)) =>
          report(
            "optional relation endpoints are unsupported. Use lone or set for absent links",
            sp
          )
        case _ => ()
      MapOf(source, if relationMany(mult) then SetOf(target) else target)

  def params(ps: List[param_decl]): List[(String, ValueType)] =
    ps.map(p => prmName(p) -> resolve(prmType(p)))

  val aliases =
    index.aliases.map { a =>
      val t = resolve(NamedTypeF(talName(a), talSpan(a)))
      t match
        case Named(n) if index.entityNames(n) && talConstraint(a).isDefined =>
          report(
            s"refined entity alias '${talName(a)}' is unsupported. Use an invariant on $n",
            talSpan(a)
          )
        case _ => ()
      talName(a) -> t
    }.toMap
  val graphs = irStateFields(ir).flatMap: sf =>
    RelationClosure.graphType(stfType(sf), ir).map(stfName(sf) -> _)
  .toMap
  val states = irStateFields(ir).map(s => stfName(s) -> resolve(stfType(s))).toMap
  val fields = index.entities.map: e =>
    val members = entFields(e).map: f =>
      if fldName(f) == "self" then report("'self' is reserved for the current entity", fldSpan(f))
      fldName(f) -> resolve(fldType(f))
    entName(e) -> members.toMap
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
    TypeScope(Map("self" -> Named(name)) ++ fields.getOrElse(name, Map.empty))
