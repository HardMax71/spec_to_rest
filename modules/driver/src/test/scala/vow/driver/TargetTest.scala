package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.ScalaTarget
import vow.Verify

import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import scala.concurrent.duration.Duration
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*
import scala.util.Using

class TargetTest extends CatsEffectSuite:
  override def munitIOTimeout: Duration =
    5.minutes

  private val resources      = Path.of("modules/driver/src/test/resources")
  private val nativeCompiler = sys.props.get("vow.native")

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

  private def run(command: Seq[String], standalone: Boolean = false): String =
    val builder = new ProcessBuilder(command.asJava).redirectError(ProcessBuilder.Redirect.INHERIT)
    if standalone then
      builder.environment().clear()
      val _ = builder.environment().put("PATH", "/nonexistent")
    val process = builder.start()
    val result  = new String(process.getInputStream.readAllBytes(), StandardCharsets.UTF_8)
    assertEquals(process.waitFor(), 0, s"${command.head} failed:\n$result")
    result.trim

  final private case class Fixture(file: Path, checked: Verify.Checked):
    val version: Int               = checked.plan.version
    val identity: (String, String) = (checked.plan.module.text, checked.plan.process)

  private def latest(inputs: List[String], folder: Path): List[Fixture] =
    val cases = inputs.zipWithIndex.map: (input, index) =>
      val file    = Files.writeString(folder.resolve(s"$index.vow"), input)
      val checked = Samples.check(input).fold(errors => fail(errors.mkString(", ")), identity)
      assert(checked.proved, checked.unresolved)
      nativeCompiler.foreach: vow =>
        val _ = run(List(vow, "check", file.toString), standalone = true)
      Fixture(file, checked)

    cases.groupBy(_.identity).toList.sortBy(_._1).map: (key, versions) =>
      val ordered = versions.sortBy(_.version)
      assertEquals(ordered.map(_.version).distinct.size, ordered.size, s"Duplicate version of $key")
      nativeCompiler.foreach: vow =>
        ordered.zip(ordered.tail).foreach: (before, after) =>
          val _ =
            run(List(vow, "diff", before.file.toString, after.file.toString), standalone = true)
      ordered.last

  private def generate(fixture: Fixture): String =
    val module =
      ScalaTarget.emit(fixture.checked, false).fold(errors => fail(errors.mkString(", ")), identity)
    List("java.", "javax.", "scala.jdk.", ".read(", "def from(").foreach: forbidden =>
      assert(!module.source.contains(forbidden), s"${module.filename} contains $forbidden")
    // Different modules can declare the same process name.
    val output =
      Files.createDirectory(fixture.file.resolveSibling(fixture.file.getFileName.toString + ".out"))
    val file = output.resolve(module.filename)
    nativeCompiler match
      case Some(vow) =>
        val _ = run(
          List(vow, "build", fixture.file.toString, "--out", output.toString),
          standalone = true
        )
        assertEquals(Files.readString(file), module.source)
      case None =>
        val _ = Files.writeString(file, module.source)
    file.toString

  private def testApps(folder: Path, demos: List[Path]): List[String] =
    val callers = demos.sortBy(_.getFileName.toString) :+ resources.resolve("GeneratedApi.scala")
    val calls = callers.map: app =>
      val name = app.getFileName.toString.stripSuffix(".scala")
      s"    $name.main(args)"
    val entry = "object TestApps:\n  def main(args: Array[String]): Unit =\n" + calls.mkString("\n")
    val main  = Files.writeString(folder.resolve("TestApps.scala"), entry)
    (main :: callers).map(_.toString)

  private def checkCallers(files: List[String], folder: Path): Unit =
    val libraries = List(classOf[Option[?]], classOf[scala.deriving.Mirror]).map(library).mkString(
      File.pathSeparator
    )
    val expected = Files.readString(resources.resolve("TestApps.expected")).trim
    compile(files, folder, libraries)
    val java      = Path.of(sys.props("java.home"), "bin", "java").toString
    val classpath = folder.toString + File.pathSeparator + libraries
    assertEquals(run(List(java, "-cp", classpath, "TestApps")), expected)
    nativeCompiler.foreach: _ =>
      val exe = folder.resolve("test-apps").toString
      val options = List(
        "scala-cli",
        "--power",
        "package",
        "--native",
        "--native-version",
        "0.5.10",
        "--scala",
        "3.6.3",
        "--server=false",
        "--jvm",
        "system",
        "--main-class",
        "TestApps",
        "-o",
        exe
      )
      val _ = run(options ++ files)
      assertEquals(run(List(exe), standalone = true), expected)

  test("compile checked decisions and run the test applications"):
    Samples.scratch.use: folder =>
      Samples.corpus.flatMap: corpus =>
        IO.blocking:
          assertEquals(corpus.size, 19)
          val examples = Using.resource(Files.walk(Path.of("examples"))): stream =>
            stream.iterator().asScala.filter(p => Files.isRegularFile(p)).toList
          val demos = examples.filter(_.toString.endsWith("Demo.scala"))
          val specs =
            examples.filter(_.toString.endsWith(".vow")) :+ resources.resolve("collisions.vow")
          val inputs = specs.map(p => Files.readString(p)) ++ corpus
          val files  = latest(inputs, folder).map(generate)
          checkCallers(testApps(folder, demos) ++ files, folder)
