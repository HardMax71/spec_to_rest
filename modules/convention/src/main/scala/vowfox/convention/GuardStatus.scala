package vowfox.convention

import vowfox.ir.GuardKeys
import vowfox.ir.generated.VowfoxGenerated.*

final case class GuardStatus(
    missing: Int = 404,
    conflict: Int = 409,
    requiresKey: Boolean = false
)

object GuardStatus:
  val property = "http_status_failure"

  // The domain cannot reuse authentication, permission or decoding failures.
  private val allowed = Map("missing" -> Set(404, 410), "conflict" -> Set(409, 423))

  def error(rule: convention_rule): Option[String] = rule match
    case ConventionRuleFull(op, `property`, Some(name), CvOk(PvInt(status)), _) =>
      allowed.get(name) match
        case None => Some(s"$op.$property expects a missing or conflict qualifier")
        case Some(codes) =>
          Option.unless(codes.contains(status.toInt))(
            s"$op.$property for $name expects ${codes.toList.sorted.mkString(" or ")}"
          )
    case _ => None

  def resolve(ir: ServiceIRFull, op: operation_decl): GuardStatus =
    val overrides = svcConventions(ir).toList.flatMap(cvdRules).collect:
      case rule @ ConventionRuleFull(name, `property`, Some(kind), CvOk(PvInt(code)), _)
          if name == operName(op) && error(rule).isEmpty => kind -> code.toInt
    val statuses = overrides.toMap
    GuardStatus(
      missing = statuses.getOrElse("missing", 404),
      conflict = statuses.getOrElse("conflict", 409),
      requiresKey = GuardKeys.required(ir, op).nonEmpty
    )
