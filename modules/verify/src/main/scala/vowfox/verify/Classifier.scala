package vowfox.verify

import vowfox.ir.generated.VowfoxGenerated
import vowfox.ir.generated.VowfoxGenerated.*

enum VerifierTool derives CanEqual:
  case Z3, Alloy

object VerifierTool:
  def token(t: VerifierTool): String = t match
    case Z3    => "z3"
    case Alloy => "alloy"

  private[verify] def fromLifted(v: verifier_tool): VerifierTool = v match
    case _: VtZ3    => Z3
    case _: VtAlloy => Alloy

object Classifier:

  def classifyGlobal(ir: service_ir): VerifierTool =
    VerifierTool.fromLifted(VowfoxGenerated.classifyGlobalVerifier(ir))

  def classifyInvariant(inv: invariant_decl): VerifierTool =
    VerifierTool.fromLifted(VowfoxGenerated.classifyInvariantVerifier(inv))

  def classifyRequires(op: operation_decl, ir: service_ir): VerifierTool =
    VerifierTool.fromLifted(VowfoxGenerated.classifyRequiresVerifier(op, ir))

  def classifyEnabled(op: operation_decl, ir: service_ir): VerifierTool =
    VerifierTool.fromLifted(VowfoxGenerated.classifyEnabledVerifier(op, ir))

  def classifyPreservation(op: operation_decl, inv: invariant_decl, ir: service_ir): VerifierTool =
    VerifierTool.fromLifted(VowfoxGenerated.classifyPreservationVerifier(op, inv, ir))

  def classifyTemporal(@annotation.unused t: temporal_decl): VerifierTool =
    VerifierTool.fromLifted(VowfoxGenerated.classifyTemporalVerifier)
