package vowfox.testgen

import vowfox.ir.Naming
import vowfox.ir.TransitionContracts
import vowfox.ir.generated.VowfoxGenerated
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledOperation
import vowfox.profile.ProfiledService

final case class StatefulOutput(
    file: String,
    skips: List[TestSkip]
)

@SuppressWarnings(
  Array(
    "org.wartremover.warts.Return",
    "org.wartremover.warts.OptionPartial",
    "org.wartremover.warts.Var",
    "org.wartremover.warts.IsInstanceOf"
  )
)
object Stateful:

  final private case class BundleSpec(
      entityName: String,
      statusValue: Option[String],
      bundleName: String,
      pyVarName: String,
      pkFieldName: String,
      pkTypeExpr: type_expr
  )

  final private case class EntityBundles(
      entityName: String,
      pkFieldName: String,
      pkTypeExpr: type_expr,
      transition: Option[transition_decl],
      enumValues: List[String],
      bundles: List[BundleSpec],
      initialStatusByCreateOp: Map[String, String]
  )

  private enum InputBinding:
    case BundleDraw(bundle: BundleSpec, strictByConstruction: Boolean)
    case BundleConsume(bundle: BundleSpec, strictByConstruction: Boolean)
    case BundleUnion(bundles: List[BundleSpec], strictByConstruction: Boolean)
    case Generated(strategy: String)
    case Skip(reason: String)

  private enum RuleRole derives CanEqual:
    case CreateTarget(bundle: BundleSpec, pkProjection: String)
    // A consuming rule that may legitimately 4xx: the id returns to its
    // bundle on rejection (hypothesis's conditional-consumption idiom), so
    // the model tracks the SUT in both directions.
    case RestoreOnReject(bundle: BundleSpec, paramName: String)
    case Plain

  final private case class EventuallySpec(
      declName: String,
      methodName: String,
      observer: String,
      prettyExpr: String
  )

  private enum TemporalEmission:
    case AlwaysBlock(block: String)
    case Eventually(spec: EventuallySpec)
    case Skip(skip: TestSkip)

  private val TQ = "\"\"\""

  def emitFor(profiled: ProfiledService): StatefulOutput =
    val ir            = profiled.ir
    val entityBundles = inferEntityBundles(profiled)
    val bundles       = entityBundles.flatMap(_.bundles)
    val machName      = s"${svcName(ir)}StateMachine"
    val testName      = s"TestStateful${svcName(ir)}"

    val opsConcrete = svcOperations(ir)
    val rulesAndSkips = profiled.operations.flatMap: pop =>
      if StubOps.isStub(profiled, pop) then
        List(
          (
            Left(()),
            List(TestSkip(pop.operationName, "stateful_rule", StubOps.skipReason(pop)))
          )
        )
      else if pop.requiresAuth.nonEmpty then
        List(
          (
            Left(()),
            List(TestSkip(pop.operationName, "stateful_rule", StubOps.authSkipReason(pop)))
          )
        )
      else
        opsConcrete.find(o => operName(o) == pop.operationName) match
          case Some(opDecl) => emitRules(pop, opDecl, ir, entityBundles)
          case None         => Nil
    val ruleBlocks = rulesAndSkips.flatMap(_._1.toOption.toList.flatten)
    val ruleSkips  = rulesAndSkips.flatMap(_._2)

    val invariantsAndSkips =
      svcInvariants(ir).zipWithIndex.map: (inv, idx) =>
        emitInvariant(inv, idx, ir)
    val invariantBlocks = invariantsAndSkips.flatMap(_._1.toList)
    val invariantSkips  = invariantsAndSkips.flatMap(_._2.toList)

    val temporalsConcrete = svcTemporals(ir)
    val temporalEmissions = temporalsConcrete.map(emitTemporal(_, ir))
    val temporalAlwaysBlocks = temporalEmissions.collect:
      case TemporalEmission.AlwaysBlock(block) => block
    val temporalEventuallySpecs = temporalEmissions.collect:
      case TemporalEmission.Eventually(spec) => spec
    val temporalSkips = temporalEmissions.collect:
      case TemporalEmission.Skip(skip) => skip

    // A RuleBasedStateMachine with zero @rule methods is invalid — Hypothesis raises
    // InvalidDefinition at runtime. When every operation is a fail-loud stub or
    // untranslatable, emit one explicit skip instead; reasons are in _testgen_skips.json.
    val py =
      if ruleBlocks.isEmpty then statefulSkipPlaceholder(ir)
      else
        renderFile(
          ir = ir,
          machineName = machName,
          testName = testName,
          bundles = bundles,
          ruleBlocks = ruleBlocks,
          invariantBlocks = invariantBlocks ++ temporalAlwaysBlocks,
          eventuallySpecs = temporalEventuallySpecs
        )

    StatefulOutput(file = py, skips = ruleSkips ++ invariantSkips ++ temporalSkips)

  private def inferEntityBundles(profiled: ProfiledService): List[EntityBundles] =
    val ir = profiled.ir
    val createOps = profiled.operations.filter: pop =>
      pop.kind match
        case _: Create | _: CreateChild => true
        case _                          => false
    val byEntity         = createOps.flatMap(pop => pop.targetEntity.map(_ -> pop)).groupBy(_._1)
    val entitiesConcrete = svcEntities(ir)
    byEntity.keys.toList.sorted.flatMap: entityName =>
      val createOpsForEntity = byEntity(entityName).map(_._2)
      val createOpNames      = createOpsForEntity.map(_.operationName).toSet
      entitiesConcrete.find(e => entName(e) == entityName).flatMap: entity =>
        val key = if vowfox.codegen.AdminModel.hasGeneratedKey(entity, ir) then
          Some(FieldDeclFull("id", NamedTypeF("Int", None), None, None))
        else primaryKey(entity)
        key.map: pk =>
          val perStatus = perStatusBundlesFor(entity, ir, createOpNames)
          perStatus match
            case Some((td, enumValues, initialByOp)) =>
              val perStatusBundles = enumValues.map: status =>
                BundleSpec(
                  entityName = entName(entity),
                  statusValue = Some(status),
                  bundleName = s"${Naming.toSnakeCase(entName(entity))}_${status.toLowerCase}_ids",
                  pyVarName = s"${Naming.toSnakeCase(entName(entity))}_${status.toLowerCase}_ids",
                  pkFieldName = fldName(pk),
                  pkTypeExpr = fldType(pk)
                )
              EntityBundles(
                entityName = entName(entity),
                pkFieldName = fldName(pk),
                pkTypeExpr = fldType(pk),
                transition = Some(td),
                enumValues = enumValues,
                bundles = perStatusBundles,
                initialStatusByCreateOp = initialByOp
              )
            case None =>
              val legacy = BundleSpec(
                entityName = entName(entity),
                statusValue = None,
                bundleName = s"${Naming.toSnakeCase(entName(entity))}_ids",
                pyVarName = s"${Naming.toSnakeCase(entName(entity))}_ids",
                pkFieldName = fldName(pk),
                pkTypeExpr = fldType(pk)
              )
              EntityBundles(
                entityName = entName(entity),
                pkFieldName = fldName(pk),
                pkTypeExpr = fldType(pk),
                transition = None,
                enumValues = Nil,
                bundles = List(legacy),
                initialStatusByCreateOp = Map.empty
              )

  private def perStatusBundlesFor(
      entity: entity_decl,
      ir: ServiceIRFull,
      createOpNames: Set[String]
  ): Option[(transition_decl, List[String], Map[String, String])] =
    val transitionsConcrete = TransitionContracts.grouped(ir)
    val td = transitionsConcrete.find(t => trnEntity(t) == entName(entity)) match
      case Some(t) => t
      case None    => return None
    val fieldsConcrete = entFields(entity)
    val field = fieldsConcrete.find(f => fldName(f) == trnField(td)) match
      case Some(f) => f
      case None    => return None
    val enumValues = enumValuesForField(field, ir) match
      case Some(vs) if vs.nonEmpty => vs
      case _                       => return None

    val opsConcrete = svcOperations(ir)
    val createDecls = opsConcrete.filter(op => createOpNames.contains(operName(op)))
    if createDecls.isEmpty then return None
    val initialByOp = createDecls.flatMap: op =>
      val outParams = operOutputs(op)
      outParams.find(p => isEntityType(prmType(p), entName(entity))).flatMap: p =>
        operEnsures(op).iterator
          .collectFirst:
            case BinaryOpF(
                  BEq(),
                  FieldAccessF(IdentifierF(b, _), f, _),
                  rhs,
                  _
                )
                if b == prmName(p) && f == trnField(td) =>
              enumLiteralOf(rhs, enumValues)
          .flatten
          .map(operName(op) -> _)
    if initialByOp.size != createDecls.size then None
    else Some((td, enumValues, initialByOp.toMap))

  private def primaryKey(entity: entity_decl): Option[field_decl] =
    val fields = entFields(entity)
    fields.find(f => fldName(f) == "id").orElse(fields.headOption)

  private def emitRules(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      ir: ServiceIRFull,
      entityBundles: List[EntityBundles]
  ): List[(Either[Unit, List[String]], List[TestSkip])] =
    val isTransition = pop.kind match
      case _: Transition => true
      case _             => false
    if isTransition then
      pop.targetEntity.flatMap(en => entityBundles.find(_.entityName == en)) match
        case Some(eb) if eb.bundles.exists(_.statusValue.isDefined) =>
          emitTransitionRules(pop, opDecl, ir, eb, entityBundles)
        case _ =>
          List(emitRule(pop, opDecl, ir, entityBundles))
    else
      List(emitRule(pop, opDecl, ir, entityBundles))

  private def emitTransitionRules(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      ir: ServiceIRFull,
      eb: EntityBundles,
      entityBundles: List[EntityBundles]
  ): List[(Either[Unit, List[String]], List[TestSkip])] =
    val td            = eb.transition.get
    val rulesConcrete = trnRules(td)
    val matchingRules = rulesConcrete.filter(r => trlVia(r) == pop.operationName)
    if matchingRules.isEmpty then List(emitRule(pop, opDecl, ir, entityBundles))
    else
      val pathParamNames = pop.endpoint.pathParams.map(_.name)
      if pathParamNames.size != 1 || pop.endpoint.bodyParams.nonEmpty || pop.endpoint.queryParams.nonEmpty
      then List(emitRule(pop, opDecl, ir, entityBundles))
      else
        val pathParam = pathParamNames.head
        matchingRules.distinctBy(tr => (trlFrom(tr), trlTo(tr))).map: tr =>
          buildTransitionMoveRule(pop, opDecl, ir, eb, tr, pathParam)

  private def buildTransitionMoveRule(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      ir: ServiceIRFull,
      eb: EntityBundles,
      tr: transition_rule,
      pathParam: String
  ): (Either[Unit, List[String]], List[TestSkip]) =
    val fromBundle = eb.bundles.find(_.statusValue.contains(trlFrom(tr)))
    val toBundle   = eb.bundles.find(_.statusValue.contains(trlTo(tr)))
    (fromBundle, toBundle) match
      case (Some(fb), Some(tb)) =>
        val funcName =
          s"${Naming.toSnakeCase(operName(opDecl))}_from_${trlFrom(tr).toLowerCase}_to_${trlTo(tr).toLowerCase}"
        // Requires the recognizer cannot reduce to membership plus a status
        // restriction (item counts, input-to-field equalities, time windows)
        // may legitimately reject a bundle-drawn id, so such transitions take
        // the same tolerant path as when-guarded ones.
        val extraRequires = recognizeStatusRestriction(opDecl, ir).isEmpty
        val alternatives = eb.transition.toList.flatMap(trnRules).filter(r =>
          trlVia(r) == operName(opDecl) && trlFrom(r) == trlFrom(tr)
        )
        val destinations = alternatives.map(trlTo).distinct
        val observation =
          for
            td <- eb.transition
            if destinations.size > 1
            relation <-
              TransitionContracts.rowRelations(ir, eb.entityName).find(name =>
                flattenAndAll(operRequires(opDecl)).exists(r => isKeyExistsConj(r, pathParam, name))
              )
          yield (
            relation,
            trnField(td),
            destinations.flatMap: status =>
              eb.bundles.find(_.statusValue.contains(status)).map(b => (status, b.pyVarName))
          )
        val body = buildTransitionMoveBlock(
          pop = pop,
          opDecl = opDecl,
          from = trlFrom(tr),
          to = trlTo(tr),
          fromBundle = fb,
          toBundle = tb,
          pathParam = pathParam,
          guarded = alternatives.forall(r => trlGuard(r).isDefined) || extraRequires,
          observation = observation,
          funcName = funcName
        )
        (Right(List(body)), Nil)
      case _ =>
        val skip = TestSkip(
          operName(opDecl),
          s"stateful_transition[${trlFrom(tr)}_to_${trlTo(tr)}]",
          s"unknown enum value for transition '${trlFrom(tr)} -> ${trlTo(tr)}'"
        )
        (Right(Nil), List(skip))

  private def buildTransitionMoveBlock(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      from: String,
      to: String,
      fromBundle: BundleSpec,
      toBundle: BundleSpec,
      pathParam: String,
      guarded: Boolean,
      observation: Option[(String, String, List[(String, String)])],
      funcName: String
  ): String =
    val ruleArgs  = s"target=${toBundle.pyVarName}, $pathParam=consumes(${fromBundle.pyVarName})"
    val sigParams = s"self, $pathParam"
    val sb        = new StringBuilder
    sb.append(s"    @rule($ruleArgs)\n")
    sb.append(s"    def $funcName($sigParams):\n")
    sb.append(
      s"        $TQ${TestFormat.escapeDocstring(operationSummary(opDecl))} (transition $from -> $to)$TQ\n"
    )
    sb.append(s"        response = ${TestFormat.requestCallExpr(pop)}\n")
    val successCode = pop.endpoint.successStatus
    if guarded && observation.isEmpty then
      sb.append(s"        if response.status_code == $successCode:\n")
      sb.append(s"            return $pathParam\n")
      sb.append("        elif 400 <= response.status_code < 500:\n")
      sb.append("            return multiple()\n")
      sb.append(
        "        else:\n            assert False, f\"unexpected status {response.status_code}: {response.text}\"\n"
      )
    else
      if guarded then
        sb.append("        if 400 <= response.status_code < 500:\n")
        sb.append("            return multiple()\n")
      sb.append(s"        assert response.status_code == $successCode, response.text\n")
      // With several possible destinations only the observed one may supply a future bundle.
      observation.foreach: (relation, field, destinations) =>
        val options = destinations.map(d => ExprToPython.pyString(d._1)).mkString("[", ", ", "]")
        sb.append(
          s"        rows = state_snapshot(_INT_KEYED_STATE)[${ExprToPython.pyString(relation)}]\n"
        )
        sb.append(
          s"        current = (rows.get($pathParam) or rows[str($pathParam)])[${ExprToPython.pyString(field)}]\n"
        )
        sb.append(s"        assert current in $options\n")
        destinations.filterNot(_._1 == to).foreach: (status, target) =>
          sb.append(s"        if current == ${ExprToPython.pyString(status)}:\n")
          sb.append(s"            self._pending.setdefault('$target', []).append($pathParam)\n")
          sb.append("            return multiple()\n")
      sb.append(s"        return $pathParam\n")
    // Hypothesis rule targets are static. Transfer an unexpected but legal
    // destination through its own targeted rule instead of losing the ID.
    observation.foreach: (_, _, destinations) =>
      destinations.filterNot(_._1 == to).foreach: (status, target) =>
        sb.append(s"\n    @precondition(lambda self: bool(self._pending.get('$target')))\n")
        sb.append(s"    @rule(target=$target)\n")
        sb.append(s"    def route_${funcName}_${status.toLowerCase}(self):\n")
        sb.append(s"        return self._pending['$target'].pop()\n")
    sb.toString

  private def emitRule(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      ir: ServiceIRFull,
      entityBundles: List[EntityBundles]
  ): (Either[Unit, List[String]], List[TestSkip]) =
    val (role, roleSkips) = inferCreateRole(pop, opDecl, entityBundles)
    val pathParamNames    = pop.endpoint.pathParams.map(_.name).toSet
    val bodyParamNames    = pop.endpoint.bodyParams.map(_.name).toSet
    val queryParamNames   = pop.endpoint.queryParams.map(_.name).toSet
    val allParams         = pathParamNames ++ bodyParamNames ++ queryParamNames

    val statusRestriction = recognizeStatusRestriction(opDecl, ir)

    val bindings = operInputs(opDecl)
      .filter(p => allParams.contains(prmName(p)))
      .map: p =>
        prmName(p) -> bindForInput(
          prmName(p),
          prmType(p),
          pop,
          ir,
          entityBundles,
          statusRestriction
        )
    val skipped = bindings.collect:
      case (n, InputBinding.Skip(r)) =>
        TestSkip(operName(opDecl), "stateful_rule", s"input '$n': $r")
    if skipped.nonEmpty then (Right(Nil), skipped ++ roleSkips)
    else
      val stateFields = stateFieldNames(ir)
      // A delete over status-partitioned bundles fans out to one rule per
      // bundle, each consuming its own: a non-consuming union leaks deleted
      // ids into later draws and breaks every strict rule downstream.
      val isDelete = pop.kind match
        case _: Deletea => true
        case _          => false
      val unionParam = bindings.collectFirst {
        case (n, InputBinding.BundleUnion(bundles, unionStrict)) if isDelete =>
          (n, bundles, unionStrict)
      }
      unionParam match
        case Some((paramName, bundles, unionStrict)) =>
          val ruleBodies = bundles.map: b =>
            val perBundle = bindings.map {
              case (n, _) if n == paramName =>
                // Consuming is what fixes the stale-id leak; strictness stays
                // whatever the recognizer derived, so unrecognized requires
                // keep the tolerant 4xx path.
                n -> InputBinding.BundleConsume(b, strictByConstruction = unionStrict)
              case other => other
            }
            // A tolerant consuming delete restores the id on 4xx, since the
            // row survives a rejected call.
            val perBundleRole =
              if unionStrict then role else RuleRole.RestoreOnReject(b, paramName)
            buildRuleBlock(
              pop = pop,
              opDecl = opDecl,
              bindings = perBundle,
              role = perBundleRole,
              stateFields = stateFields,
              ir = ir,
              nameSuffix = b.statusValue.map(v => s"_from_${v.toLowerCase}").getOrElse("")
            )
          (Right(ruleBodies), roleSkips)
        case None =>
          val ruleBody = buildRuleBlock(
            pop = pop,
            opDecl = opDecl,
            bindings = bindings,
            role = role,
            stateFields = stateFields,
            ir = ir
          )
          (Right(List(ruleBody)), roleSkips)

  private def stateFieldNames(ir: ServiceIRFull): Set[String] =
    irStateFieldNames(ir).toSet

  private def inferCreateRole(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      entityBundles: List[EntityBundles]
  ): (RuleRole, List[TestSkip]) =
    val isCreateLike = pop.kind match
      case _: Create | _: CreateChild => true
      case _                          => false
    if !isCreateLike then
      (RuleRole.Plain, Nil)
    else
      pop.targetEntity.flatMap(en => entityBundles.find(_.entityName == en)) match
        case None => (RuleRole.Plain, Nil)
        case Some(eb) =>
          val targetBundle =
            if eb.bundles.exists(_.statusValue.isDefined) then
              eb.initialStatusByCreateOp.get(operName(opDecl)).flatMap: status =>
                eb.bundles.find(_.statusValue.contains(status))
            else eb.bundles.headOption
          targetBundle match
            case None => (RuleRole.Plain, Nil)
            case Some(bundle) =>
              projectionForCreateOutput(opDecl, bundle) match
                case Some(proj) => (RuleRole.CreateTarget(bundle, proj), Nil)
                case None =>
                  val skip = TestSkip(
                    operName(opDecl),
                    "stateful_create_target",
                    s"Create operation has no output of entity type '${bundle.entityName}' " +
                      s"or PK type '${typeName(bundle.pkTypeExpr).getOrElse("?")}'; " +
                      "emitting parameter-less rule without a = bundle"
                  )
                  (RuleRole.Plain, List(skip))

  private def projectionForCreateOutput(
      opDecl: operation_decl,
      bundle: BundleSpec
  ): Option[String] =
    val outputs = operOutputs(opDecl)
    outputs match
      case List(p) if isEntityType(prmType(p), bundle.entityName) =>
        // Entity outputs nest under the spec's output name.
        Some(
          s"response_data[${ExprToPython.pyString(prmName(p))}][${ExprToPython.pyString(bundle.pkFieldName)}]"
        )
      case _ =>
        outputs
          .find(o => sameNamedType(prmType(o), bundle.pkTypeExpr))
          .map(o => s"response_data[${ExprToPython.pyString(prmName(o))}]")
          .orElse(
            outputs
              .find(o => prmName(o) == bundle.pkFieldName)
              .map(o => s"response_data[${ExprToPython.pyString(prmName(o))}]")
          )

  private def enumValuesForField(
      field: field_decl,
      ir: ServiceIRFull
  ): Option[List[String]] =
    VowfoxGenerated.enumValuesForField(field, svcEnums(ir), svcTypeAliases(ir))

  final private[testgen] case class StatusRestriction(
      stateFieldName: String,
      inputName: String,
      perFieldRestrictions: Map[String, Set[String]]
  )

  private[testgen] def recognizeStatusRestriction(
      opDecl: operation_decl,
      ir: ServiceIRFull
  ): Option[StatusRestriction] =
    val stateFields = stateFieldNames(ir)
    val inputs      = operInputs(opDecl).map(prmName).toSet
    val conjuncts   = flattenAndAll(operRequires(opDecl))
    val keyExists = conjuncts.iterator
      .flatMap(c =>
        keyExistencePair(c).filter((in, st) => inputs.contains(in) && stateFields.contains(st))
      )
      .nextOption()
    keyExists.flatMap: (inputName, stateName) =>
      var perField     = Map.empty[String, Set[String]]
      var unrecognized = false
      conjuncts.foreach: c =>
        if isKeyExistsConj(c, inputName, stateName) || isTrueLit(c) then ()
        else
          fieldRestrictionConjunct(c, inputName, stateName) match
            case Some((fieldName, allowed)) =>
              val merged = perField.get(fieldName) match
                case Some(existing) => existing.intersect(allowed)
                case None           => allowed
              perField = perField.updated(fieldName, merged)
            case None => unrecognized = true
      if unrecognized then None
      else Some(StatusRestriction(stateName, inputName, perField))

  private def fieldRestrictionConjunct(
      c: expr,
      inputName: String,
      stateName: String
  ): Option[(String, Set[String])] =
    c match
      case BinaryOpF(BEq(), lhs, rhs, _) =>
        fieldNameIfStateIndex(lhs, inputName, stateName).flatMap: fname =>
          enumLitName(rhs).map(lit => (fname, Set(lit)))
      case BinaryOpF(BIn(), lhs, SetLiteralF(elems, _), _) =>
        fieldNameIfStateIndex(lhs, inputName, stateName).flatMap: fname =>
          val maybeSet = elems.map(enumLitName)
          if maybeSet.forall(_.isDefined) then Some((fname, maybeSet.flatten.toSet))
          else None
      case _ => None

  private def bindForInput(
      paramName: String,
      paramType: type_expr,
      pop: ProfiledOperation,
      ir: ServiceIRFull,
      entityBundles: List[EntityBundles],
      statusRestriction: Option[StatusRestriction]
  ): InputBinding =
    val targetEbBundles = pop.targetEntity.flatMap: en =>
      entityBundles
        .find(eb => eb.entityName == en && sameNamedType(paramType, eb.pkTypeExpr))
    val pkFieldNameMatch = entityBundles.find: eb =>
      sameNamedType(paramType, eb.pkTypeExpr) &&
        (paramName == eb.pkFieldName || paramName == s"${Naming.toSnakeCase(eb.entityName)}_id")
    val typeMatches = entityBundles.filter(eb => sameNamedType(paramType, eb.pkTypeExpr))
    val uniqueTypeMatch = typeMatches match
      case head :: Nil => Some(head)
      case _           => None

    val matchingEb =
      if pop.uploads.exists(_.field == paramName) then None
      else
        pop.kind match
          // A create receives data, not its own generated key. Only named references can use a bundle.
          case _: Create | _: CreateChild => pkFieldNameMatch
          case _                          => targetEbBundles.orElse(pkFieldNameMatch).orElse(uniqueTypeMatch)

    matchingEb match
      case Some(eb) =>
        val perStatus       = eb.bundles.exists(_.statusValue.isDefined)
        val applicableSr    = statusRestriction.filter(_.inputName == paramName)
        val transitionField = eb.transition.map(trnField)
        val statusFilter: Option[Set[String]] = (applicableSr, transitionField) match
          case (Some(sr), Some(tf)) => sr.perFieldRestrictions.get(tf)
          case _                    => None
        val activeBundles =
          if !perStatus then eb.bundles
          else
            statusFilter match
              case Some(allowed) => eb.bundles.filter(_.statusValue.exists(allowed.contains))
              case None          => eb.bundles
        val isDelete = pop.kind match
          case _: Deletea => true
          case _          => false
        val strictByConstruction = applicableSr.exists: sr =>
          transitionField match
            case Some(tf) => sr.perFieldRestrictions.keys.forall(_ == tf)
            case None     => sr.perFieldRestrictions.isEmpty
        activeBundles match
          case Nil =>
            InputBinding.Skip(s"no bundle matches restriction for entity '${eb.entityName}'")
          case head :: Nil =>
            // Only consume when success is guaranteed by construction; otherwise a 4xx
            // would leave the row in the SUT while the bundle has dropped its id.
            if isDelete && strictByConstruction then
              InputBinding.BundleConsume(head, strictByConstruction = true)
            else InputBinding.BundleDraw(head, strictByConstruction)
          case multi =>
            // Deletes over a multi-bundle union fan out downstream into one
            // consuming rule per bundle, so the recognizer's strictness
            // carries through unmasked; per-bundle draws satisfy any status
            // restriction by construction (activeBundles is already
            // filtered).
            InputBinding.BundleUnion(multi, strictByConstruction)
      case None =>
        val ctx       = StrategyCtx.OperationInput(pop.operationName, paramName)
        val overrides = TestStrategyOverrides.from(ir)
        val atoms = svcOperations(ir)
          .find(o => operName(o) == pop.operationName)
          .map(o => flattenEnsures(operRequires(o)))
          .getOrElse(Nil)
        TestFormat.inputStrategy(pop, paramName, overrides)(Strategies.expressionForInput(
          paramType,
          ir,
          ctx,
          overrides,
          paramName,
          atoms
        )) match
          case StrategyExpr.Code(text) => InputBinding.Generated(text)
          case StrategyExpr.Skip(r)    => InputBinding.Skip(r)

  private def buildRuleBlock(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      bindings: List[(String, InputBinding)],
      role: RuleRole,
      stateFields: Set[String],
      ir: ServiceIRFull,
      nameSuffix: String = ""
  ): String =
    val sb        = new StringBuilder
    val ruleArgs  = ruleDecoratorArgs(bindings, role)
    val funcName  = Naming.toSnakeCase(operName(opDecl)) + nameSuffix
    val sigParams = ("self" :: bindings.map(_._1)).mkString(", ")

    sb.append(s"    @rule($ruleArgs)\n")
    sb.append(s"    def $funcName($sigParams):\n")
    sb.append(s"        $TQ${TestFormat.escapeDocstring(operationSummary(opDecl))}$TQ\n")
    sb.append(s"        response = ${TestFormat.requestCallExpr(pop)}\n")

    val classicBundleInputNames = bindings.collect:
      case (n, InputBinding.BundleDraw(_, _) | InputBinding.BundleConsume(_, _)) => n
    val generatedInputNames = bindings.collect { case (n, InputBinding.Generated(_)) => n }.toSet
    val classicSatisfied =
      operRequires(opDecl).forall: r =>
        requiresIsSatisfiedByBundles(
          r,
          classicBundleInputNames.toSet,
          stateFields,
          generatedInputNames,
          ir
        )
    val anyBundleBinding = bindings.exists:
      case (
            _,
            _: (InputBinding.BundleDraw | InputBinding.BundleConsume | InputBinding.BundleUnion)
          ) =>
        true
      case _ => false
    val allBundleBindingsStrict = bindings.forall:
      case (_, InputBinding.BundleDraw(_, s))    => s
      case (_, InputBinding.BundleConsume(_, s)) => s
      case (_, InputBinding.BundleUnion(_, s))   => s
      case _                                     => true
    val recognizedStrict = anyBundleBinding && allBundleBindingsStrict
    // A create rule is only strict when its requires are satisfied by
    // construction: a state-membership guard over a generated input (fresh
    // email, say) legitimately 4xxes once hypothesis shrinks onto colliding
    // minimal values, so those rules branch and return an empty bundle draw.
    val expectsStrictSuccess = classicSatisfied || recognizedStrict

    val successCode = pop.endpoint.successStatus
    if expectsStrictSuccess then
      sb.append(s"        assert response.status_code == $successCode, response.text\n")
      role match
        case RuleRole.CreateTarget(_, proj) =>
          sb.append("        response_data = response.json() if response.content else {}\n")
          sb.append(s"        return $proj\n")
        case RuleRole.RestoreOnReject(_, _) =>
          sb.append("        return multiple()\n")
        case RuleRole.Plain =>
          ()
    else
      role match
        case RuleRole.CreateTarget(_, proj) =>
          sb.append(s"        if response.status_code == $successCode:\n")
          sb.append("            response_data = response.json() if response.content else {}\n")
          sb.append(s"            return $proj\n")
          sb.append(
            "        elif 400 <= response.status_code < 500:\n            return multiple()\n"
          )
          sb.append(
            "        else:\n            assert False, f\"unexpected status {response.status_code}: {response.text}\"\n"
          )
        case RuleRole.RestoreOnReject(_, param) =>
          sb.append(
            s"        if response.status_code == $successCode:\n            return multiple()\n"
          )
          sb.append(
            s"        elif 400 <= response.status_code < 500:\n            return $param\n"
          )
          sb.append(
            "        else:\n            assert False, f\"unexpected status {response.status_code}: {response.text}\"\n"
          )
        case RuleRole.Plain =>
          sb.append(
            s"        if response.status_code == $successCode:\n            pass\n"
          )
          sb.append(
            "        elif 400 <= response.status_code < 500:\n            pass\n"
          )
          sb.append(
            "        else:\n            assert False, f\"unexpected status {response.status_code}: {response.text}\"\n"
          )
    sb.toString

  private def ruleDecoratorArgs(
      bindings: List[(String, InputBinding)],
      role: RuleRole
  ): String =
    val targetArg = role match
      case RuleRole.CreateTarget(b, _)    => List(s"target=${b.pyVarName}")
      case RuleRole.RestoreOnReject(b, _) => List(s"target=${b.pyVarName}")
      case RuleRole.Plain                 => Nil
    val paramArgs = bindings.map: (name, b) =>
      val rhs = b match
        case InputBinding.BundleDraw(bundle, _)    => bundle.pyVarName
        case InputBinding.BundleConsume(bundle, _) => s"consumes(${bundle.pyVarName})"
        case InputBinding.BundleUnion(bs, _) =>
          val joined = bs.map(_.pyVarName).mkString(", ")
          s"st.one_of($joined)"
        case InputBinding.Generated(text) => text
        case InputBinding.Skip(_)         => "st.nothing()"
      s"$name=$rhs"
    (targetArg ++ paramArgs).mkString(", ")

  private def emitInvariant(
      inv: invariant_decl,
      idx: Int,
      ir: ServiceIRFull
  ): (Option[String], Option[TestSkip]) =
    val ctx        = TestCtx.forInvariants(ir)
    val name       = invName(inv).getOrElse(s"anon_$idx")
    val methodName = Naming.toSnakeCase(name)
    ExprToPython.translate(invBody(inv), ctx) match
      case Translated.Skip(reason, _) =>
        val skip = TestSkip("<invariants>", s"stateful_invariant[$name]", reason)
        (None, Some(skip))
      case Translated.Emit(text) =>
        val sb = new StringBuilder
        sb.append("    @invariant()\n")
        sb.append(s"    def invariant_$methodName(self):\n")
        sb.append(
          s"        ${TQ}invariant $name: ${TestFormat.escapeDocstring(TestFormat.prettyOneLine(invBody(inv)))}$TQ\n"
        )
        sb.append("        post_state = state_snapshot(_INT_KEYED_STATE)\n")
        sb.append(
          s"        assert $text, ${ExprToPython.pyString(s"invariant violated: $name")}\n"
        )
        (Some(sb.toString), None)

  private def emitTemporal(
      decl: temporal_decl,
      ir: ServiceIRFull
  ): TemporalEmission =
    val ctx = TestCtx.forInvariants(ir)
    tmpBody(decl) match
      case TbAlways(arg) =>
        ExprToPython.translate(arg, ctx) match
          case Translated.Skip(reason, _) =>
            TemporalEmission.Skip(
              TestSkip("<temporals>", s"stateful_temporal_always[${tmpName(decl)}]", reason)
            )
          case Translated.Emit(text) =>
            val methodName = Naming.toSnakeCase(tmpName(decl))
            val sb         = new StringBuilder
            sb.append("    @invariant()\n")
            sb.append(s"    def temporal_always_$methodName(self):\n")
            sb.append(
              s"        ${TQ}temporal always(${tmpName(decl)}): ${TestFormat.escapeDocstring(TestFormat.prettyOneLine(arg))}$TQ\n"
            )
            sb.append("        post_state = state_snapshot(_INT_KEYED_STATE)\n")
            sb.append(
              s"        assert $text, ${ExprToPython.pyString(s"temporal always violated: ${tmpName(decl)}")}\n"
            )
            TemporalEmission.AlwaysBlock(sb.toString)
      case TbEventually(arg) =>
        ExprToPython.translate(arg, ctx) match
          case Translated.Skip(reason, _) =>
            TemporalEmission.Skip(
              TestSkip("<temporals>", s"stateful_temporal_eventually[${tmpName(decl)}]", reason)
            )
          case Translated.Emit(text) =>
            val methodName = Naming.toSnakeCase(tmpName(decl))
            val flagName   = s"_eventually_seen_$methodName"
            val sb         = new StringBuilder
            sb.append("    @invariant()\n")
            sb.append(s"    def temporal_eventually_observe_$methodName(self):\n")
            sb.append(
              s"        ${TQ}temporal eventually(${tmpName(decl)}): ${TestFormat.escapeDocstring(TestFormat.prettyOneLine(arg))}$TQ\n"
            )
            sb.append("        post_state = state_snapshot(_INT_KEYED_STATE)\n")
            sb.append(s"        if $text:\n")
            sb.append(s"            self.$flagName = True\n")
            TemporalEmission.Eventually(
              EventuallySpec(
                declName = tmpName(decl),
                methodName = methodName,
                observer = sb.toString,
                prettyExpr = TestFormat.prettyOneLine(arg)
              )
            )
      case TbFairness(_) =>
        TemporalEmission.Skip(
          TestSkip(
            "<temporals>",
            s"stateful_temporal_fairness[${tmpName(decl)}]",
            "a finite sample cannot establish weak fairness; use a bounded trace query"
          )
        )
      case TbInvalid(raw) =>
        TemporalEmission.Skip(
          TestSkip(
            "<temporals>",
            s"stateful_temporal[${tmpName(decl)}]",
            "only always(P), eventually(P), fairness(op) are recognized; got " +
              s"${raw.getClass.getSimpleName}"
          )
        )

  private def statefulSkipPlaceholder(ir: ServiceIRFull): String =
    s"""|${TQ}Auto-generated stateful tests for ${svcName(ir)}.
        |
        |No Hypothesis RuleBasedStateMachine could be built: every operation is a
        |fail-loud stub or references constructs that cannot be turned into a
        |@rule, and a state machine with zero rules is invalid. This phase is
        |skipped; see tests/_testgen_skips.json for the per-clause reasons.
        |${TQ}
        |import pytest
        |
        |
        |def test_stateful_all_skipped():
        |    pytest.skip(
        |        "no stateful rules generated: every operation is a fail-loud "
        |        "stub or untranslatable (see tests/_testgen_skips.json)"
        |    )
        |""".stripMargin

  private def renderFile(
      ir: ServiceIRFull,
      machineName: String,
      testName: String,
      bundles: List[BundleSpec],
      ruleBlocks: List[String],
      invariantBlocks: List[String],
      eventuallySpecs: List[EventuallySpec]
  ): String =
    val needsConsumes = ruleBlocks.exists(_.contains("consumes("))
    val needsMultiple = ruleBlocks.exists(_.contains("multiple()"))
    val needsPending  = ruleBlocks.exists(_.contains("self._pending"))
    val statefulImports = List(
      "RuleBasedStateMachine",
      "Bundle",
      "rule",
      "initialize",
      "invariant"
    ) ++ (if needsConsumes then List("consumes") else Nil) ++
      (if needsMultiple then List("multiple") else Nil) ++
      (if needsPending then List("precondition") else Nil)
    val statefulImportLine =
      statefulImports.map("    " + _ + ",").mkString("\n")

    val strategySpecs = Strategies.forIR(ir)
    val strategyImport =
      if strategySpecs.isEmpty then ""
      else
        val names = strategySpecs.map(_.functionName).sorted.mkString(",\n    ")
        s"""|from tests.strategies import (
            |    $names,
            |)
            |
            |""".stripMargin

    val bundleDecls =
      if bundles.isEmpty then ""
      else
        bundles
          .map(b => s"    ${b.pyVarName} = Bundle(${ExprToPython.pyString(b.bundleName)})")
          .mkString("\n") + "\n\n"

    val eventuallyResetLines = eventuallySpecs
      .map(s => s"        self._eventually_seen_${s.methodName} = False")
      .mkString("\n")
    val initializeBlock =
      val initPending = if needsPending then "        self._pending = {}\n" else ""
      val resetBody =
        if eventuallyResetLines.isEmpty then "        client.post(\"/admin/reset\")\n"
        else
          s"""|        client.post("/admin/reset")
              |$eventuallyResetLines
              |""".stripMargin
      s"""|    @initialize()
          |    def _reset(self):
          |${initPending}$resetBody
          |""".stripMargin

    val teardownBlock =
      if eventuallySpecs.isEmpty then ""
      else
        val events = eventuallySpecs.map: s =>
          val label = ExprToPython.pyString(s"eventually ${s.declName}: ${s.prettyExpr}")
          s"""        event($label + (" observed" if self._eventually_seen_${s.methodName} else " pending"))"""
        s"""|    def teardown(self):
            |${events.mkString("\n")}
            |
            |""".stripMargin

    val eventuallyObserverBlocks = eventuallySpecs.map(_.observer)
    val allInvariantBlocks       = invariantBlocks ++ eventuallyObserverBlocks

    val ruleSection = ruleBlocks.mkString("\n")

    val invariantSection =
      if allInvariantBlocks.isEmpty then ""
      else "\n" + allInvariantBlocks.mkString("\n")

    s"""|${TQ}Auto-generated stateful tests for ${svcName(ir)}.
        |
        |Builds a Hypothesis RuleBasedStateMachine: each spec operation becomes a
        |@rule that performs the real HTTP call; entity ids returned from Create
        |operations flow through Bundles into Read/Update/Delete rules; global
        |invariants are checked after every step against /admin/state.
        |
        |See tests/_testgen_skips.json for clauses skipped during translation.
        |${TQ}
        |import datetime
        |import hashlib
        |import re
        |
        |from hypothesis import HealthCheck, ${
         if eventuallySpecs.nonEmpty then "event, " else ""
       }settings
        |from hypothesis import strategies as st
        |from hypothesis.stateful import (
        |$statefulImportLine
        |)
        |
        |from tests.conftest import client, request_without_redirects, state_snapshot
        |${TestFormat.pythonPredicates(ruleBlocks ++ allInvariantBlocks)}
        |from tests.redaction import redact
        |
        |_INT_KEYED_STATE = frozenset({${StateKeys.intKeyed(ir).map(n => s"\"$n\"").mkString(
         ", "
       )}})
        |
        |${strategyImport}class $machineName(RuleBasedStateMachine):
        |
        |${bundleDecls}${initializeBlock}${ruleSection}${invariantSection}
        |
        |${teardownBlock}$machineName.TestCase.settings = settings(
        |    max_examples=25,
        |    stateful_step_count=20,
        |    deadline=None,
        |    suppress_health_check=[
        |        HealthCheck.too_slow,
        |        HealthCheck.function_scoped_fixture,
        |        HealthCheck.filter_too_much,
        |    ],
        |)
        |$testName = $machineName.TestCase
        |""".stripMargin

  private def operationSummary(op: operation_decl): String =
    val req = operRequires(op)
      .filterNot(isTrueLit)
      .map(TestFormat.prettyOneLine)
      .mkString("; ")
    val ens = operEnsures(op).map(TestFormat.prettyOneLine).mkString("; ")
    val parts = List(
      Option.when(req.nonEmpty)(s"requires: $req"),
      Option.when(ens.nonEmpty)(s"ensures: $ens")
    ).flatten
    if parts.isEmpty then operName(op) else s"${operName(op)}: ${parts.mkString(" | ")}"

  private def requiresIsSatisfiedByBundles(
      e: expr,
      bundleInputs: Set[String],
      stateFields: Set[String],
      generatedInputs: Set[String],
      ir: ServiceIRFull
  ): Boolean =
    e match
      case _ if isTrueLit(e) => true
      case _
          if keyExistencePair(e)
            .exists((in, st) => bundleInputs.contains(in) && stateFields.contains(st)) =>
        true
      // A length/shape bound on a generated input counts as satisfied only
      // when the strategy builder provably encoded it: same recognizer,
      // same verdict (an unsupported atom like `x != y` stays tolerant).
      case _
          if free_vars(e).distinct.sizeIs == 1 &&
            generatedInputs.contains(free_vars(e).head) &&
            Strategies.inputAtomEncodable(e, free_vars(e).head, ir) =>
        true
      case BinaryOpF(BAnd(), l, r, _) =>
        requiresIsSatisfiedByBundles(l, bundleInputs, stateFields, generatedInputs, ir) &&
        requiresIsSatisfiedByBundles(r, bundleInputs, stateFields, generatedInputs, ir)
      case _ => false
