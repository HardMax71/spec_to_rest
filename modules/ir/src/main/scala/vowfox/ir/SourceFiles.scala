package vowfox.ir

import vowfox.ir.generated.VowfoxGenerated.span_t

// Spans from independent files can have identical coordinates in the extracted IR.
final class SourceFiles private (lookup: span_t => Option[String]):
  def fileFor(span: span_t): Option[String] =
    lookup(span)

object SourceFiles:
  val empty: SourceFiles = new SourceFiles(_ => None)

  private[vowfox] def from(lookup: span_t => Option[String]): SourceFiles =
    new SourceFiles(lookup)
