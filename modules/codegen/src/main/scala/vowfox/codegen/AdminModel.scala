package vowfox.codegen

import vowfox.convention.ScalarState
import vowfox.ir.TransitionContracts
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.TypeMap

object AdminModel:

  final case class Projection(
      entityName: String,
      keyFieldName: String,
      valueShape: ProjectionValue
  )

  enum ProjectionValue derives CanEqual:
    case PrimitiveField(fieldName: String)
    case EntityRow
    case SeqRows
    case ScalarStateColumn(columnName: String)

  // Keep the test-only routers, strategy generators and OpenAPI in sync.
  def seedTargets(ir: ServiceIRFull): List[entity_decl] =
    val transitioned = svcTransitions(ir).map(trnEntity).toSet
    val needed       = svcOperations(ir).flatMap(seedBindings(_, ir)).map(_.entity).toSet
    svcEntities(ir).filter(e => transitioned.contains(entName(e)) || needed.contains(e))

  final case class SeedBinding(input: String, state: String, entity: entity_decl, key: String)

  def seedBindings(op: operation_decl, ir: ServiceIRFull): List[SeedBinding] =
    val inputs = operInputs(op).map(prmName).toSet
    (for
      atom           <- flattenAndAll(operRequires(op))
      (input, state) <- keyExistencePair(atom).toList if inputs(input)
      sf             <- irStateFields(ir).find(f => stfName(f) == state).toList
      projection     <- projectionFor(sf, ir).toList
      if projection.valueShape == ProjectionValue.EntityRow
      entity <- svcEntities(ir).find(e => entName(e) == projection.entityName).toList
      if TransitionContracts.rowRelations(ir, entName(entity)).contains(state)
      if primaryKeyField(entity, ir).contains(projection.keyFieldName)
    yield SeedBinding(input, state, entity, projection.keyFieldName)).distinct

  // Entity names the /admin/state handler must query rows for: every
  // projection except the scalar-state columns, in state-field order.
  def entityBackedProjectionNames(ir: ServiceIRFull): List[String] =
    irStateFields(ir)
      .flatMap(f => projectionFor(f, ir))
      .filter(p =>
        p.valueShape match
          case ProjectionValue.ScalarStateColumn(_) => false
          case _                                    => true
      )
      .map(_.entityName)
      .distinct

  def unbackedStateFieldNames(ir: ServiceIRFull): Set[String] =
    irStateFields(ir)
      .filter(f => projectionFor(f, ir).isEmpty)
      .map(stfName)
      .toSet

  def projectionFor(f: state_field_decl, ir: ServiceIRFull): Option[Projection] =
    stfType(f) match
      case RelationTypeF(k, _, v, _) =>
        inferRelationProjection(k, v, ir)
      case NamedTypeF(_, _) if ScalarState.fieldNames(ir).contains(stfName(f)) =>
        Some(
          Projection(
            "",
            "",
            ProjectionValue.ScalarStateColumn(ScalarState.columnName(stfName(f)))
          )
        )
      case NamedTypeF(name, _) =>
        svcEntities(ir)
          .find(e => entName(e) == name)
          .flatMap(e =>
            primaryKeyField(e).map(pk => Projection(name, pk, ProjectionValue.EntityRow))
          )
      // A seq of entities projects onto the entity's table ordered by its
      // synthesized serial pk: insertion order is append order.
      case SeqTypeF(NamedTypeF(name, _), _) =>
        svcEntities(ir)
          .find(e => entName(e) == name)
          .map(_ => Projection(name, "id", ProjectionValue.SeqRows))
      case _ => None

  private def inferRelationProjection(
      k: type_expr,
      v: type_expr,
      ir: ServiceIRFull
  ): Option[Projection] =
    val kName      = typeName(k)
    val vName      = typeName(v)
    val entityList = svcEntities(ir)
    (kName, vName) match
      case (Some(kn), Some(vn)) if entityList.exists(e => entName(e) == vn) =>
        for
          entity <- entityList.find(e => entName(e) == vn)
          key <- if isInteger(k, ir) && hasGeneratedKey(entity, ir) then Some("id")
                 else entFields(entity).find(f => typeName(fldType(f)).contains(kn)).map(fldName)
        yield Projection(vn, key, ProjectionValue.EntityRow)
      case (Some(kn), Some(vn)) =>
        entityList
          .find: e =>
            val ef = entFields(e)
            ef.exists(f => typeName(fldType(f)).contains(kn)) &&
            ef.exists(f => typeName(fldType(f)).contains(vn))
          .flatMap: e =>
            val ef = entFields(e)
            for
              keyField <- ef.find(f => typeName(fldType(f)).contains(kn))
              valField <- ef.find(f =>
                            typeName(fldType(f)).contains(vn) && fldName(f) != fldName(keyField)
                          )
            yield Projection(
              entName(e),
              fldName(keyField),
              ProjectionValue.PrimitiveField(fldName(valField))
            )
      case _ => None

  private def isInteger(t: type_expr, ir: ServiceIRFull): Boolean =
    val aliases = svcTypeAliases(ir).map(a => talName(a) -> talType(a)).toMap
    typeName(TypeMap.resolveTypeExpr(t, aliases)).contains("Int")

  def hasGeneratedKey(e: entity_decl, ir: ServiceIRFull): Boolean =
    !entFields(e).exists(f => fldName(f) == "id") && svcOperations(ir).exists: op =>
      val outputs = operOutputs(op)
      outputs.exists(p => prmName(p) == "id" && isInteger(prmType(p), ir)) &&
      outputs.exists(p => typeName(prmType(p)).contains(entName(e)))

  def primaryKeyField(e: entity_decl, ir: ServiceIRFull): Option[String] =
    if hasGeneratedKey(e, ir) then Some("id") else primaryKeyField(e)

  def primaryKeyField(e: entity_decl): Option[String] =
    val fs = entFields(e)
    fs.find(f => fldName(f) == "id").map(fldName).orElse(fs.headOption.map(fldName))
