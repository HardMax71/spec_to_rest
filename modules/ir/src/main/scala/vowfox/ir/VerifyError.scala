package vowfox.ir

import vowfox.ir.generated.VowfoxGenerated.SpanT
import vowfox.ir.generated.VowfoxGenerated.span_t

sealed trait VerifyError derives CanEqual
object VerifyError:
  final case class Parse(errors: List[ParseError])                               extends VerifyError
  final case class Build(message: String, span: Option[SpanT])                   extends VerifyError
  final case class Translator(message: String, span: Option[span_t] = None)      extends VerifyError
  final case class AlloyTranslator(message: String, span: Option[span_t] = None) extends VerifyError
  final case class Backend(message: String, cause: Option[String])               extends VerifyError

final case class ParseError(line: Int, column: Int, message: String)
