package vowfox.convention

import vowfox.ir.generated.VowfoxGenerated.*

object OperationFlags:
  def enabled(ir: ServiceIRFull, property: String): Set[String] =
    svcConventions(ir).toList.flatMap(cvdRules).collect {
      case ConventionRuleFull(op, `property`, None, CvOk(PvBool(true)), _) => op
    }.toSet
