package vowfox.lint

import vowfox.ir.IrIndex
import vowfox.ir.generated.VowfoxGenerated.*

object UndefinedRef extends LintPass:
  val code = "L02"

  def run(ir: service_ir): List[LintDiagnostic] =
    val out    = List.newBuilder[LintDiagnostic]
    val global = IrIndex.serviceNames(ir)

    def emit(refs: List[(String, Option[span_t])]): Unit =
      refs.foreach { case (name, span) =>
        out += LintDiagnostic(
          code,
          LintLevel.Error,
          s"undefined identifier '$name'",
          span
        )
      }

    def check(expr: expr, scope: Set[String]): Unit =
      emit(walkUndefinedExpr(expr, scope.toList))

    for op <- svcOperations(ir) do
      val opScope = global ++ operInputs(op).map(prmName) ++
        operOutputs(op).map(prmName)
      operRequires(op).foreach(check(_, opScope))
      operEnsures(op).foreach(check(_, opScope))

    svcInvariants(ir).foreach(inv => check(invBody(inv), global))
    for t <- svcTemporals(ir) do
      tmpBody(t) match
        case TbFairness(_) => ()
        case b             => check(temporalArg(b), global)
    svcFacts(ir).foreach(f => check(fctBody(f), global))

    for e <- svcEntities(ir) do
      val entScope = global + "self" ++ entFields(e).map(fldName)
      entFields(e).foreach(f => fldDefault(f).foreach(check(_, entScope + "value")))
      entInvariants(e).foreach(check(_, entScope))

    for a <- svcTypeAliases(ir) do talConstraint(a).foreach(check(_, global + "value"))

    for fn <- svcFunctions(ir) do
      check(fncBody(fn), global ++ fncParams(fn).map(prmName))

    for p <- svcPredicates(ir) do
      check(prdBody(p), global ++ prdParams(p).map(prmName))

    for tr <- svcTransitions(ir) do
      val entFieldNames = svcEntities(ir)
        .filter(e => entName(e) == trnEntity(tr))
        .map(e => entFields(e).map(fldName).toSet)
        .headOption
        .getOrElse(Set.empty)
      val trScope = global ++ entFieldNames + "self"
      for rule <- trnRules(tr) do
        val inputs = svcOperations(ir).find(op => operName(op) == trlVia(rule)).map(op =>
          operInputs(op).map(prmName)
        )
        if inputs.isEmpty then
          emit(List(trlVia(rule) -> trlSpan(rule)))
        trlGuard(rule).foreach(check(_, trScope ++ inputs.getOrElse(Nil)))

    out.result()
