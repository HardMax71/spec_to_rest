package vowfox.ir

import vowfox.ir.generated.VowfoxGenerated.*

object GuardKeys:
  // Only an unconditional input membership in a state relation establishes a required row.
  // Never hoist an access through a disjunction, implication or nested expression.
  def required(ir: service_ir, op: operation_decl): List[expr] =
    val inputs = operInputs(op).map(prmName).toSet
    val relations = irStateFields(ir).collect:
      case field if keyed(stfType(field)) => stfName(field)
    flattenAndAll(operRequires(op)).filter: atom =>
      keyExistencePair(atom).exists((key, state) => inputs(key) && relations.contains(state))

  private def keyed(t: type_expr): Boolean = t match
    case _: RelationTypeF | _: MapTypeF => true
    case _                              => false
