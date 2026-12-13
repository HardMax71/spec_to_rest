package vowfox.parser.testutil

import cats.effect.IO
import vowfox.ir.generated.VowfoxGenerated.ServiceIRFull
import vowfox.parser.Builder
import vowfox.parser.Parse

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

object SpecFixtures:

  def loadIR(name: String, directory: String = "spec"): IO[ServiceIRFull] =
    IO.blocking(Files.readString(Paths.get(s"fixtures/$directory/$name.spec")))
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

  def buildExpectingError(label: String, source: String): IO[String] =
    Parse.parseSpec(source).flatMap:
      case Left(err) => IO.pure(err.errors.map(_.message).mkString("; "))
      case Right(parsed) =>
        Builder.buildIR(parsed.tree).flatMap:
          case Left(err) => IO.pure(err.message)
          case Right(_) =>
            IO.raiseError(new AssertionError(s"expected a parse/build error for $label"))

  def checkGolden(path: Path, output: String): IO[Unit] =
    val actual = output.stripSuffix("\n")
    IO.blocking(Files.readString(path).stripSuffix("\n")).flatMap: expected =>
      if actual == expected then IO.unit
      else
        IO.blocking {
          val diffPath = Files.createTempFile("scala-", "-" + path.getFileName.toString)
          Files.writeString(diffPath, actual)
        }.flatMap: diffPath =>
          IO.raiseError(
            new AssertionError(s"Output differs from $path. Scala output written to $diffPath")
          )
