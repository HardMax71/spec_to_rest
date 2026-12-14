package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.ScalaTarget

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

class TargetTest extends CatsEffectSuite:
  private def library(cls: Class[?]): String =
    Path.of(cls.getProtectionDomain.getCodeSource.getLocation.toURI).toString

  private def compile(files: List[String], output: Path, libraries: String): Unit =
    val options = List(
      "-d",
      output.toString,
      "-classpath",
      libraries,
      "-Werror",
      "-Yexplicit-nulls",
      "-Wunused:all",
      "-language:strictEquality",
      "-color:never"
    )
    val result = dotty.tools.dotc.Main.process((options ++ files).toArray)
    assert(!result.hasErrors, "Generated modules must compile against the Scala libraries alone.")

  private def runDemo(output: Path, libraries: String): Unit =
    val java = Path.of(sys.props("java.home"), "bin", "java")
    val process = new ProcessBuilder(
      java.toString,
      "-cp",
      output.toString + File.pathSeparator + libraries,
      "QuoteDemo"
    )
      .redirectErrorStream(true).start()
    val result = new String(process.getInputStream.readAllBytes(), StandardCharsets.UTF_8)
    assertEquals(process.waitFor(), 0, result)
    assertEquals(result.trim, "Commit(Sent(12500),List(Customer_Quote(12500,1)))")

  test("compile the 19 research processes and run the freight upgrade on an independent JVM"):
    Samples.scratch.use: folder =>
      for
        corpus  <- Samples.corpus
        quote   <- Samples.read(Samples.second)
        factory <- Samples.read("examples/manufacturing.vow")
        refund  <- Samples.read("examples/refunds.vow")
        _ <- IO.blocking:
               assertEquals(corpus.size, 19)
               val programs = quote :: factory :: refund :: corpus
               val files = programs.zipWithIndex.map: (input, i) =>
                 val result = Samples.check(input).flatMap(ScalaTarget.emit(_, false))
                 val module = result.fold(errors => fail(errors.mkString(", ")), identity)
                 val dst    = folder.resolve(i.toString + module.filename)
                 Files.writeString(dst, module.source).toString
               val libraries =
                 List(classOf[Option[?]], classOf[scala.deriving.Mirror]).map(library).mkString(
                   File.pathSeparator
                 )
               compile(files :+ "examples/freight/QuoteDemo.scala", folder, libraries)
               runDemo(folder, libraries)
      yield ()
