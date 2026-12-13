package vowfox.codegen

import vowfox.convention.FieldRefinements
import vowfox.ir.PrettyPrint
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledService

object RefinementDiagnostics:
  def warnings(service: ProfiledService): List[String] =
    val ir     = service.ir
    val target = service.profile
    def inspect(
        site: String,
        t: type_expr,
        inlineWhere: Option[expr],
        boundary: Option[String],
        stored: Boolean = false
    ): List[String] =
      val rules = FieldRefinements.reduceField(t, inlineWhere, ir)
      val incomplete = rules.unsupported.map: e =>
        s"$site needs a runtime check for ${PrettyPrint.expr(e)}. Request validation and storage may omit it."
      val checks = Option.when(rules.hasStringRules || rules.numeric.nonEmpty)(boundary).flatten
      incomplete ++ checks.map(b => s"$site needs runtime validation $b.") ++
        Option.when(rules.patterns.size > 1)(
          s"$site has several patterns. OpenAPI describes only one."
        ) ++
        Option.when(rules.patterns.nonEmpty && target.database == "sqlite" && stored)(
          s"$site needs a regex check before writing to SQLite."
        )

    val fields = svcEntities(ir).flatMap: entity =>
      entFields(entity).flatMap: f =>
        val name = fldName(f)
        val site = s"${entName(entity)}.$name"
        val boundary =
          if name == "id" then Some("when accepting an explicit identifier")
          else if target.language == "python" && SensitiveFields.isSensitive(name) then
            Some("after unwrapping SecretStr")
          else None
        inspect(site, fldType(f), fldDefault(f), boundary, stored = true)

    val parameters = svcOperations(ir).flatMap: op =>
      val name      = operName(op)
      val operation = service.operations.find(_.operationName == name)
      val body      = operation.toList.flatMap(_.endpoint.bodyParams).map(_.name).toSet
      val shared =
        for
          current    <- operation
          targetName <- current.targetEntity
          entity     <- service.entities.find(_.entityName == targetName)
          if OperationContext.from(current, entity).matchesEntityCreateShape
          decl <- svcEntities(ir).find(d => entName(d) == targetName)
        yield entFields(decl)
      val inputs = operInputs(op).flatMap: p =>
        val boundary =
          if !body(prmName(p)) then Some("for path, query or unbound inputs")
          else if shared.exists(_.forall(f =>
              fldName(f) != prmName(p) ||
                typeName(FieldRefinements.effectiveType(fldType(f))) != typeName(
                  FieldRefinements.effectiveType(prmType(p))
                )
            ))
          then
            Some("because the shared create schema uses the entity's field type")
          else None
        inspect(s"$name.${prmName(p)}", prmType(p), None, boundary)
      val outputs = operOutputs(op).flatMap: p =>
        inspect(s"$name.${prmName(p)}", prmType(p), None, Some("before returning the result"))
      inputs ++ outputs
    (fields ++ parameters).distinct
