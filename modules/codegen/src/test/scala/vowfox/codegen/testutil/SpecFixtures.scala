package vowfox.codegen.testutil

import cats.effect.IO
import vowfox.ir.generated.VowfoxGenerated.ServiceIRFull
import vowfox.parser.Builder
import vowfox.parser.Parse
import vowfox.profile.Annotate
import vowfox.profile.ProfiledService

import java.nio.file.Files
import java.nio.file.Paths

object SpecFixtures:

  def loadIR(name: String): IO[ServiceIRFull] =
    IO.blocking(Files.readString(Paths.get(s"fixtures/spec/$name.spec")))
      .flatMap(buildFromSource(name, _))

  def buildFromSource(label: String, source: String): IO[ServiceIRFull] =
    Parse.parseSpec(source).flatMap:
      case Left(err) =>
        IO.raiseError(new AssertionError(s"parse errors for $label: ${err.errors}"))
      case Right(parsed) =>
        Builder.buildIR(parsed.tree).flatMap:
          case Left(err) =>
            IO.raiseError(new AssertionError(s"build error for $label: ${err.message}"))
          case Right(ir) => IO.pure(ir)

  def loadProfiled(
      name: String,
      target: String = "python-fastapi-postgres"
  ): IO[ProfiledService] =
    loadIR(name).map(ir => Annotate.buildProfiledService(ir, target))
