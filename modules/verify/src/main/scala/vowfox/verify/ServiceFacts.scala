package vowfox.verify

import vowfox.ir.IrIndex
import vowfox.ir.generated.VowfoxGenerated.*

private[verify] object ServiceFacts:
  def stateError(ir: service_ir, body: expr): Option[String] =
    allSubexprs(body).collectFirst:
      case _: PrimeF | _: PreF => "a service fact can only refer to a single state"
    .orElse:
      walkUndefinedExpr(body, IrIndex.serviceNames(ir).toList).headOption.map: (name, _) =>
        s"'$name' is not in scope in a service fact"

  def spans(ir: service_ir): List[span_t] =
    svcFacts(ir).flatMap(fctSpan)

  def constraints(ir: service_ir): String =
    if svcFacts(ir).isEmpty && svcInvariants(ir).isEmpty then "state constraints"
    else if svcFacts(ir).isEmpty then "invariants"
    else if svcInvariants(ir).isEmpty then "service facts"
    else "service facts and invariants"

  def contributingNames(ir: service_ir, core: List[RelatedSpan]): List[String] =
    val spans = core.map(_.span).toSet
    svcFacts(ir).zip(names(ir)).collect:
      case (fact, name) if spans.isEmpty || fctSpan(fact).exists(spans.contains) =>
        name

  private def names(ir: service_ir): List[String] =
    svcFacts(ir).zipWithIndex.map: (f, index) =>
      fctName(f).getOrElse(s"fact_$index")

  def related(ir: service_ir): List[RelatedSpan] =
    svcFacts(ir).zip(names(ir)).flatMap: (f, name) =>
      fctSpan(f).map(RelatedSpan(_, s"service fact '$name'"))
