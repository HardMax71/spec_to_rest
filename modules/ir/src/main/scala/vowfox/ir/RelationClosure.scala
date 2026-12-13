package vowfox.ir

import vowfox.ir.generated.VowfoxGenerated.*

object RelationClosure:
  val name        = "closure"
  val unsupported = "closure is only supported by bounded Alloy verification"

  def graphType(t: type_expr, ir: service_ir): Option[String] = t match
    case RelationTypeF(NamedTypeF(src, _), _, NamedTypeF(dst, _), _)
        if src == dst && ir.idx.entityNames(src) => Some(src)
    case _ => None

  def firstUse(ir: service_ir): Option[expr] =
    val roots = stateAssumptions(ir) ++ svcTemporals(ir).map(t => temporalArg(tmpBody(t))) ++
      svcOperations(ir).flatMap(op => operRequires(op) ++ operEnsures(op)) ++
      svcEntities(ir).flatMap(e => entInvariants(e) ++ entFields(e).flatMap(fldDefault)) ++
      svcTypeAliases(ir).flatMap(talConstraint) ++ svcFunctions(ir).map(fncBody) ++
      svcPredicates(ir).map(prdBody) ++ svcTransitions(ir).flatMap(trnRules).flatMap(trlGuard)
    roots.iterator.flatMap(allSubexprs).find:
      case CallF(IdentifierF(n, _), _, _) => n == name
      case _                              => false
