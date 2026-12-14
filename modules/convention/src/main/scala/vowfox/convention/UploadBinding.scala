package vowfox.convention

import vowfox.ir.generated.VowfoxGenerated.*

final case class UploadBinding(field: String, media: String, cardinality: String)

object UploadBinding:
  val property = "upload"

  def shape(t: type_expr): Option[String] = t match
    case NamedTypeF("String", _)                 => Some("one")
    case OptionTypeF(NamedTypeF("String", _), _) => Some("optional")
    case SeqTypeF(NamedTypeF("String", _), _)    => Some("many")
    case _                                       => None

  private def resolve(ir: ServiceIRFull, op: String, field: String): Option[String] =
    svcOperations(ir).find(o => operName(o) == op).flatMap(o =>
      operInputs(o).find(p => prmName(p) == field).flatMap(p => shape(prmType(p)))
    )

  def error(rule: convention_rule, ir: ServiceIRFull): Option[String] = rule match
    case ConventionRuleFull(op, `property`, Some(field), CvOk(PvString(media)), _) =>
      if !media.matches("[a-z0-9][a-z0-9.+-]*/[a-z0-9][a-z0-9.+-]*") then
        Some("upload requires one lowercase media type, such as application/pdf")
      else
        Option.when(resolve(ir, op, field).isEmpty)(
          s"$op.upload needs a String, Option[String] or Seq[String] input without aliases named '$field'"
        )
    case _ => None

  def bindings(ir: ServiceIRFull): Map[String, List[UploadBinding]] =
    svcConventions(ir).toList.flatMap(cvdRules).flatMap {
      case ConventionRuleFull(op, `property`, Some(field), CvOk(PvString(media)), _) =>
        resolve(ir, op, field).map(kind => op -> UploadBinding(field, media, kind))
      case _ => None
    }.groupMap(_._1)(_._2)
