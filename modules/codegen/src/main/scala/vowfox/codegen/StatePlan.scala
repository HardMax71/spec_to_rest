package vowfox.codegen

import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledEntity
import vowfox.profile.ProfiledField
import vowfox.profile.ProfiledService
import vowfox.profile.TypeMap

// Target-neutral analysis of whether a spec's state round-trips through a
// generated bridge: which relations hydrate from which tables, which scalars
// ride the service_state singleton, and the first reason it cannot. The type
// predicates are the only target-specific part (python and go spell their
// domain types differently), so emitters inject them.
object StatePlan:

  final case class RelationPlan(
      stateField: String,
      entity: ProfiledEntity,
      keyField: Option[ProfiledField],
      valueField: Option[ProfiledField],
      isSeq: Boolean = false
  ):
    def generatedKey: Boolean =
      keyField.exists(k => k.fieldName == "id" && !entity.fields.exists(_.fieldName == "id"))

    def isEntityRow: Boolean =
      valueField.isEmpty && !isSeq

  final case class ScalarPlan(stateField: String, columnName: String)

  final case class Plan(
      relations: List[RelationPlan],
      scalars: List[ScalarPlan],
      configuredBaseUrl: Boolean = false
  ):
    def entityRowRelations: List[RelationPlan] =
      relations.filter(_.isEntityRow).distinctBy(_.entity.entityName)
    def hasState: Boolean =
      relations.nonEmpty || scalars.nonEmpty || configuredBaseUrl

  // Persist every nested field on an entity. Hydration of a projected
  // relation, however, only needs the field that supplies its value.
  final private[codegen] class NestedRows(service: ProfiledService, plan: Plan):
    private def fields(
        entity: ProfiledEntity,
        fs: List[ProfiledField]
    ): List[(ProfiledField, ProfiledEntity)] =
      fs.flatMap: f =>
        KernelTypes.fieldKind(service.ir, entity.entityName, f.fieldName).collect:
          case KernelTypes.Kind.EntitySetOf(name) => name
        .flatMap(name => EmitShared.nestedEntity(service, name)).map(f -> _)

    def nestedFieldsOf(entity: ProfiledEntity): List[(ProfiledField, ProfiledEntity)] =
      fields(entity, entity.fields)

    def nestedRefs(r: RelationPlan): List[(ProfiledField, ProfiledEntity)] =
      fields(r.entity, r.valueField.fold(r.entity.fields)(List(_)))

    val nestedByName: Map[String, ProfiledEntity] =
      plan.relations.flatMap(r => nestedFieldsOf(r.entity)).map((_, e) => e.entityName -> e).toMap
    val nestedEntities: List[ProfiledEntity] = nestedByName.values.toList.sortBy(_.entityName)
    val ownerRels: Set[String] =
      plan.relations.filter(r => nestedRefs(r).nonEmpty).map(_.stateField).toSet

  private[codegen] def bridge(
      profiled: ProfiledService,
      scalarField: ProfiledField => Boolean,
      keySupported: ProfiledField => Boolean,
      scalarKind: String => Boolean = _ => true
  ): Either[String, Plan] =
    import KernelTypes.Kind

    def supports(kind: Option[Kind], nullable: Boolean): Boolean = kind match
      case Some(Kind.Scalar(base))             => scalarKind(base)
      case Some(Kind.EnumK(_))                 => true
      case Some(Kind.SetOf(_) | Kind.SeqOf(_)) => !nullable
      case Some(Kind.EntitySetOf(name)) =>
        !nullable && EmitShared.nestedEntity(profiled, name).exists { entity =>
          entity.fields.forall { field =>
            KernelTypes.fieldKind(profiled.ir, entity.entityName, field.fieldName) match
              // Bridge conversions support only one level of entity collections.
              case Some(Kind.EntitySetOf(_)) => false
              case nested                    => supports(nested, field.nullable) || scalarField(field)
          }
        }
      case Some(Kind.OptOf(inner)) => inner match
          case Kind.SetOf(_) | Kind.SeqOf(_) | Kind.EntitySetOf(_) => false
          case _                                                   => supports(Some(inner), nullable = false)
      case None => false

    analyze(
      profiled,
      fieldSupported = field =>
        scalarField(field) || profiled.entities.find(_.fields.exists(_ eq field)).exists { owner =>
          supports(
            KernelTypes.fieldKind(profiled.ir, owner.entityName, field.fieldName),
            field.nullable
          )
        },
      keySupported = keySupported,
      seqSupported = true
    )

  def analyze(
      profiled: ProfiledService,
      fieldSupported: ProfiledField => Boolean,
      keySupported: ProfiledField => Boolean,
      seqSupported: Boolean = false
  ): Either[String, Plan] =
    val ir        = profiled.ir
    val byName    = profiled.entities.map(e => e.entityName -> e).toMap
    val relations = List.newBuilder[RelationPlan]
    val scalars   = List.newBuilder[ScalarPlan]
    val problems  = List.newBuilder[String]

    for sf <- irStateFields(ir) do
      val name = stfName(sf)
      AdminModel.projectionFor(sf, ir) match
        case None => () // unbacked: hydrates to the target's zero value, like /admin/state's null
        case Some(p) =>
          p.valueShape match
            case AdminModel.ProjectionValue.ScalarStateColumn(col) =>
              scalars += ScalarPlan(name, col)
            case shape =>
              byName.get(p.entityName) match
                case None =>
                  problems += s"state field '$name' projects onto unknown entity '${p.entityName}'"
                case Some(entity) =>
                  val unsupported = entity.fields.filterNot(fieldSupported)
                  if unsupported.nonEmpty then
                    problems += s"state field '$name': entity '${p.entityName}' has field types the bridge cannot marshal (${unsupported.map(_.domainType).distinct.mkString(", ")})"
                  else if shape == AdminModel.ProjectionValue.SeqRows then
                    if !seqSupported then
                      problems += s"state field '$name': seq-valued state is not bridgeable on this target"
                    else
                      // Ordered by the synthesized serial pk, which is not a
                      // profiled field; the bridge reinserts in seq order.
                      relations += RelationPlan(name, entity, None, None, isSeq = true)
                  else
                    val keyField = entity.fields.find(_.fieldName == p.keyFieldName).orElse:
                      Option.when(
                        p.keyFieldName == "id" && shape == AdminModel.ProjectionValue.EntityRow
                      )(
                        vowfox.profile.Annotate.generatedKey(profiled.profile)
                      )
                    keyField match
                      case None =>
                        problems += s"state field '$name': key field '${p.keyFieldName}' not on '${p.entityName}'"
                      case Some(key) =>
                        if !keySupported(key) then
                          problems += s"state field '$name': key '${p.keyFieldName}' must be a non-optional scalar"
                        else
                          val valueField = shape match
                            case AdminModel.ProjectionValue.PrimitiveField(vf) =>
                              entity.fields.find(_.fieldName == vf)
                            case _ => None
                          shape match
                            case AdminModel.ProjectionValue.PrimitiveField(vf)
                                if valueField.isEmpty =>
                              problems += s"state field '$name': value field '$vf' not on '${p.entityName}'"
                            case _ =>
                              relations += RelationPlan(name, entity, Some(key), valueField)

    // A seq projection rewrites its entity's whole table on persist, so any
    // second projection over the same entity, seq or keyed, would be
    // clobbered; fail closed on both shapes.
    val seqEntities = relations.result().filter(_.isSeq).map(_.entity.entityName)
    for r <- relations.result() if !r.isSeq && seqEntities.contains(r.entity.entityName) do
      problems += s"state field '${r.stateField}' shares entity '${r.entity.entityName}' with a seq projection; persists would clobber each other"
    for
      (entityName, rs) <- relations.result().filter(_.isSeq).groupBy(_.entity.entityName)
      if rs.sizeIs > 1
    do
      problems += s"state fields ${rs.map(_.stateField).sorted.mkString(", ")} are seq projections over the same entity '$entityName'; persists would clobber each other"

    val aliases = svcTypeAliases(ir).map(a => talName(a) -> talType(a)).toMap
    val configuredBaseUrl = irStateFields(ir).exists: field =>
      stfName(field) == "base_url" && AdminModel.projectionFor(field, ir).isEmpty &&
        (TypeMap.resolveTypeExpr(stfType(field), aliases) match
          case NamedTypeF("String", _) => true
          case _                       => false
        )
    def unchanged(lhs: expr, rhs: expr): Boolean = (lhs, rhs) match
      case (
            PrimeF(IdentifierF("base_url", _), _),
            IdentifierF("base_url", _) | PreF(IdentifierF("base_url", _), _)
          ) => true
      case _ => false
    def changesBaseUrl(e: expr): Boolean = e match
      case BinaryOpF(BEq(), l, r, _) if unchanged(l, r) || unchanged(r, l) => false
      case _                                                               => collectPrimedIdentifiers(List(e)).contains("base_url")
    if configuredBaseUrl && svcOperations(ir).exists(op =>
        flattenAndAll(operEnsures(op)).exists(changesBaseUrl)
      )
    then
      problems += "configured base_url is read-only and cannot persist changes"
    val built       = Plan(relations.result(), scalars.result(), configuredBaseUrl)
    val persistable = built.entityRowRelations.map(_.entity.entityName).toSet
    for r <- built.relations if !r.isEntityRow && !r.isSeq do
      if !persistable.contains(r.entity.entityName) then
        problems += s"state field '${r.stateField}' projects a single column of '${r.entity.entityName}', which no entity-valued state field covers; mutations could not be written back"

    problems.result() match
      case first :: _ => Left(first)
      case Nil        => Right(built)
