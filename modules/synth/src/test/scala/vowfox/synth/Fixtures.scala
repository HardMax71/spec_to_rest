package vowfox.synth

import cats.effect.IO
import vowfox.convention.Classify
import vowfox.dafny.DafnyMethodHeader
import vowfox.dafny.DafnyOutput
import vowfox.dafny.Generator as DafnyGenerator
import vowfox.ir.generated.VowfoxGenerated.ServiceIRFull
import vowfox.ir.generated.VowfoxGenerated.classificationOperationName
import vowfox.ir.generated.VowfoxGenerated.operation_classification
import vowfox.parser.Builder
import vowfox.parser.Parse

import java.nio.file.Files
import java.nio.file.Paths

object Fixtures:

  def loadIR(name: String): IO[ServiceIRFull] =
    IO.blocking(Files.readString(Paths.get(s"fixtures/spec/$name.spec")))
      .flatMap: src =>
        Parse.parseSpec(src).flatMap:
          case Left(e) => IO.raiseError(new AssertionError(s"parse failed: $e"))
          case Right(parsed) =>
            Builder.buildIR(parsed.tree).flatMap:
              case Left(e)   => IO.raiseError(new AssertionError(s"build failed: ${e.message}"))
              case Right(ir) => IO.pure(ir)

  def loadHeader(
      specName: String,
      opName: String
  ): IO[(operation_classification, DafnyMethodHeader, String)] =
    loadIR(specName).map: ir =>
      val classifications = Classify.classifyOperations(ir)
      val c = classifications
        .find(c => classificationOperationName(c) == opName)
        .getOrElse(throw new AssertionError(s"operation $opName not found"))
      val out: DafnyOutput =
        DafnyGenerator.generate(ir).toOption.getOrElse(throw new AssertionError("dafny gen failed"))
      val h = out.methods
        .find(_.name == opName)
        .getOrElse(throw new AssertionError(s"header $opName missing"))
      (c, h, out.text)
