package vowfox.ir

import vowfox.ir.generated.VowfoxGenerated.*

import scala.util.boundary

object TransitionContracts:
  final case class Error(operation: String, message: String, span: Option[span_t])
  private type Result = Either[Error, ServiceIRFull]

  def rowRelations(ir: service_ir, entity: String): List[String] =
    irStateFields(ir).collect:
      case sf if stfType(sf) match
            case RelationTypeF(_, _: MultLone | _: MultOne, NamedTypeF(n, _), _) => n == entity
            case MapTypeF(_, NamedTypeF(n, _), _)                                => n == entity
            case _                                                               => false
          => stfName(sf)

  // A second declaration on the same status field contributes more alternatives.
  // Keep the original order for generated tests and verifiable method signatures.
  def grouped(ir: service_ir): List[transition_decl] =
    val declarations = svcTransitions(ir)
    def key(t: transition_decl) =
      (trnEntity(t), trnField(t))
    val byField = declarations.groupBy(key)
    declarations.distinctBy(key).map:
      case td: TransitionDeclFull => td.copy(d = byField(key(td)).flatMap(trnRules))

  def lower(source: service_ir): Either[Error, ServiceIRFull] = boundary[Result]:
    val ir = source match
      case s: ServiceIRFull => s
    val operations = svcOperations(ir).map(op => operName(op) -> op).toMap
    val lowered = grouped(ir).foldLeft(operations): (ops, td) =>
      trnRules(td).groupBy(trlVia).foldLeft(ops):
        case (acc, (via, rules)) =>
          val span = rules.headOption.flatMap(trlSpan)
          val op = acc.getOrElse(
            via,
            boundary.break(Left(Error(via, s"Unknown transition operation '$via'", span)))
          )
          acc.updated(via, attach(ir, td, op, rules))
    Right(ir.copy(g = svcOperations(ir).map(op => lowered(operName(op)))))

  def qualifyGuard(guard: expr, fields: List[field_decl], inputs: List[String], row: expr): expr =
    // Qualify fields before replacing self, so the inserted lookup is never
    // rewritten as another field with the same spelling.
    val qualified = fields.map(fldName).filterNot(inputs.contains).foldLeft(guard): (e, name) =>
      subst(name, FieldAccessF(IdentifierF("self", spanOf(row)), name, spanOf(guard)), e)
    subst("self", row, qualified)

  private def attach(
      ir: ServiceIRFull,
      td: transition_decl,
      op: operation_decl,
      rules: List[transition_rule]
  )(using boundary.Label[Result]): operation_decl =
    val via = operName(op)
    def origin(rule: transition_rule): transition_decl =
      svcTransitions(ir).find(t => trnRules(t).contains(rule)).getOrElse(td)
    val first = rules.headOption.fold(td)(origin)
    def fail(
        reason: String,
        sp: Option[span_t] = trnSpan(first),
        decl: transition_decl = first
    ): Nothing =
      boundary.break(Left(Error(via, s"Transition ${trnName(decl)} via $via: $reason", sp)))
    val entity = trnEntity(td)
    val fields = svcEntities(ir).find(e => entName(e) == entity).map(entFields)
      .getOrElse(fail(s"unknown entity '$entity'"))
    val field = trnField(td)
    val statuses = fields.find(f => fldName(f) == field)
      .flatMap(f => enumValuesForField(f, svcEnums(ir), svcTypeAliases(ir)))
      .getOrElse(fail(s"$entity.$field must be an enum"))
    val relations = rowRelations(ir, entity)
    val inputs    = operInputs(op).map(prmName)
    if inputs.contains("self") then fail("'self' is reserved for the current entity")
    val requirements = flattenAndAll(operRequires(op))
    val candidates =
      for
        state <- relations
        input <- inputs
        if requirements.exists(r => isKeyExistsConj(r, input, state))
      yield (state, input)
    val (state, key) = candidates match
      case pair :: Nil => pair
      case _ => fail(
          s"expected one input with a membership requirement such as 'id in rows' identifying a $entity"
        )
    val sp         = rules.headOption.flatMap(trlSpan)
    val id         = IdentifierF(key, sp)
    val before     = IdentifierF(state, sp)
    val after      = PrimeF(before, sp)
    val row        = IndexF(before, id, sp)
    val status     = FieldAccessF(row, field, sp)
    val nextStatus = FieldAccessF(IndexF(after, id, sp), field, sp)
    def scoped(guard: expr, decl: transition_decl): expr =
      val nodes = allSubexprs(guard)
      if nodes.exists {
          case _: PrimeF | _: PreF => true
          case _                   => false
        }
      then
        fail("guards describe the current state and cannot use pre or prime", spanOf(guard), decl)
      val bound = nodes.flatMap {
        case QuantifierF(_, bs, _, _)      => bs.map(qbdVar)
        case LetF(n, _, _, _)              => List(n)
        case LambdaF(n, _, _)              => List(n)
        case SetComprehensionF(n, _, _, _) => List(n)
        case TheF(n, _, _, _)              => List(n)
        case _                             => Nil
      }
      if bound.contains(state) || bound.contains(key) || bound.contains("self") then
        fail(s"a guard binder shadows '$state', '$key' or 'self'", spanOf(guard), decl)
      qualifyGuard(guard, fields, inputs, row)

    val edges = rules.map: r =>
      val decl = origin(r)
      val at   = trlSpan(r).orElse(trnSpan(decl))
      if !statuses.contains(trlFrom(r)) || !statuses.contains(trlTo(r)) then
        fail(s"unknown $entity.$field value on ${trlFrom(r)} -> ${trlTo(r)}", at, decl)
      val source = BinaryOpF(BEq(), status, IdentifierF(trlFrom(r), at), at)
      val enabled =
        trlGuard(r).fold[expr](source)(g => BinaryOpF(BAnd(), source, scoped(g, decl), at))
      val destination = BinaryOpF(BEq(), nextStatus, IdentifierF(trlTo(r), at), at)
      (enabled, destination)
    def either(choices: List[expr]): expr =
      choices.reduceLeft((a, b) => BinaryOpF(BOr(), a, b, sp))
    val allowed =
      if rules.size > 1 && rules.forall(r => trlGuard(r).isEmpty) then
        val sources = rules.map(r => IdentifierF(trlFrom(r), trlSpan(r)))
        BinaryOpF(BIn(), status, SetLiteralF(sources, sp), sp)
      else either(edges.map(_._1))
    val target = edges.map(_._2).distinctBy(stripSpans) match
      case one :: Nil => one
      case _          => either(edges.map((a, b) => BinaryOpF(BAnd(), a, b, sp)))
    val keep = BinaryOpF(BIn(), id, after, sp)
    def append(existing: List[expr], extra: List[expr]): List[expr] =
      val known = flattenAndAll(existing).map(stripSpans).toSet
      existing ++ extra.filterNot(e => known(stripSpans(e)))
    op match
      case o: OperationDeclFull =>
        o.copy(
          d = append(operRequires(op), flattenAnd(allowed)),
          e = append(operEnsures(op), List(keep, target))
        )
