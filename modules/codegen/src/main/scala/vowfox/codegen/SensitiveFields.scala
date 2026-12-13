package vowfox.codegen

object SensitiveFields:
  def isSensitive(name: String): Boolean =
    vowfox.ir.generated.VowfoxGenerated.isSensitiveField(name)
