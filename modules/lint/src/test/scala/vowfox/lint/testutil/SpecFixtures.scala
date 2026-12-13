package vowfox.lint.testutil

import cats.effect.IO
import vowfox.ir.generated.VowfoxGenerated.ServiceIRFull
import vowfox.parser.testutil.SpecFixtures as ParserFixtures

object SpecFixtures:
  export ParserFixtures.buildFromSource
  export ParserFixtures.loadIR

  def loadLintIR(name: String): IO[ServiceIRFull] =
    loadIR(name, directory = "lint")
