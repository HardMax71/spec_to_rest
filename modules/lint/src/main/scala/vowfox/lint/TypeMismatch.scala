package vowfox.lint

import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.lint.ValueType.Truth

object TypeMismatch extends LintPass:
  val code = "L01"

  def run(ir: service_ir): List[LintDiagnostic] =
    val out = List.newBuilder[LintDiagnostic]
    def report(message: String, span: Option[span_t]): Unit =
      out += LintDiagnostic(code, LintLevel.Error, message, span)

    val types   = TypeDeclarations(ir, report)
    val checker = ExpressionTypes(types, report)
    val global  = TypeScope()
    def condition(e: expr, scope: TypeScope, context: String): Unit =
      checker.check(e, scope, Truth, context)

    for a <- svcTypeAliases(ir) do
      talConstraint(a).foreach(condition(
        _,
        global.bind("value", types.aliases(talName(a))),
        "type refinement"
      ))
    for entity <- svcEntities(ir) do
      val scope = types.entityScope(entName(entity))
      for field <- entFields(entity) do
        val value = scope.bindings(fldName(field)) match
          case ValueType.Optional(inner) => inner
          case t                         => t
        val candidate = scope.bind("value", value)
        fldDefault(field).foreach(condition(_, candidate, "field refinement"))
      entInvariants(entity).foreach(condition(_, scope, "entity invariant"))

    svcInvariants(ir).foreach(i => condition(invBody(i), global, "invariant"))
    for t <- svcTemporals(ir) do
      tmpBody(t) match
        case TbFairness(IdentifierF(n, _)) if svcOperations(ir).exists(op => operName(op) == n) =>
          ()
        case TbFairness(e) => report("fairness expects a declared operation", spanOf(e))
        case b             => condition(temporalArg(b), global, "temporal condition")
    svcFacts(ir).foreach(f => condition(fctBody(f), global, "fact"))

    def definition(name: String, body: expr, span: Option[span_t]): Unit =
      if name == vowfox.ir.RelationClosure.name then
        report("'closure' is reserved for relation reachability", span)
      val sig = types.signatures(name)
      checker.check(body, TypeScope(sig.params.toMap), sig.result, s"result of '$name'")

    svcFunctions(ir).foreach(f => definition(fncName(f), fncBody(f), fncSpan(f)))
    svcPredicates(ir).foreach(p => definition(prdName(p), prdBody(p), prdSpan(p)))

    val inputs =
      svcOperations(ir).map(op => operName(op) -> types.params(operInputs(op)).toMap).toMap
    for op <- svcOperations(ir) do
      val in      = inputs(operName(op))
      val results = types.params(operOutputs(op)).toMap
      val before  = TypeScope(in, results.keySet -- in.keySet)
      val ready = operRequires(op).foldLeft(before): (scope, e) =>
        condition(e, scope, "requires")
        scope.assuming(e, true)
      val after = ready.copy(bindings = in ++ results, postcondition = true)
      operEnsures(op).foreach(condition(_, after, "ensures"))

    for tr <- svcTransitions(ir) do
      val entity = types.entityScope(trnEntity(tr))
      for rule <- trnRules(tr) do
        val scope =
          entity.copy(bindings = entity.bindings ++ inputs.getOrElse(trlVia(rule), Map.empty))
        trlGuard(rule).foreach(condition(_, scope, "transition guard"))

    out.result()

  private[lint] def render(kind: type_mismatch_kind): String = kind match
    case TmUnaryNotOnNonBool(c) =>
      s"logical 'not' applied to a ${describeLitClass(c)} literal"
    case TmUnaryNegOnNonNumeric(c) =>
      s"arithmetic '-' applied to a ${describeLitClass(c)} literal"
    case TmArithLitMisuse(op, c) =>
      s"arithmetic '${binOpName(op)}' has a ${describeLitClass(c)} literal operand"
    case TmCompareLitMisuse(op, c) =>
      s"comparison '${binOpName(op)}' has a ${describeLitClass(c)} literal operand"
    case TmLogicalLitMisuse(op, c) =>
      s"logical '${binOpName(op)}' applied to a ${describeLitClass(c)} literal"
    case TmMembershipLitMisuse(op, c) =>
      s"'${binOpName(op)}' right operand is a ${describeLitClass(c)} literal, not a collection"
