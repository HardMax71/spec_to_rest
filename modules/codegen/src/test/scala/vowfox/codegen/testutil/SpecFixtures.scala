package vowfox.codegen.testutil

import cats.effect.IO
import vowfox.parser.testutil.SpecFixtures as ParserFixtures
import vowfox.profile.Annotate
import vowfox.profile.ProfiledService

object SpecFixtures:
  export ParserFixtures.buildFromSource
  export ParserFixtures.loadIR

  def loadProfiled(
      name: String,
      target: String = "python-fastapi-postgres"
  ): IO[ProfiledService] =
    loadIR(name).map(ir => Annotate.buildProfiledService(ir, target))
