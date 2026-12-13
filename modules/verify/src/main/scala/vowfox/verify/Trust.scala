package vowfox.verify

import vowfox.ir.generated.VowfoxGenerated
import vowfox.ir.generated.VowfoxGenerated.expr
import vowfox.ir.generated.VowfoxGenerated.service_ir
import vowfox.ir.generated.VowfoxGenerated.trust_level

enum TrustLevel derives CanEqual:
  case Sound, BestEffort

object TrustLevel:
  def token(t: TrustLevel): String = t match
    case Sound      => "sound"
    case BestEffort => "best-effort"

  private[verify] def fromLifted(t: trust_level): TrustLevel = t match
    case _: VowfoxGenerated.TlSound      => Sound
    case _: VowfoxGenerated.TlBestEffort => BestEffort

object Trust:

  def enumNames(ir: service_ir): List[String] =
    VowfoxGenerated.verifyEnumNames(ir)

  def classify(enums: List[String], exprs: List[expr]): TrustLevel =
    TrustLevel.fromLifted(VowfoxGenerated.foldTrust(enums, exprs))

  def classify(enums: List[String], e: expr): TrustLevel =
    classify(enums, List(e))
