package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Migration
import vow.ScalaChecks
import vow.ScalaTarget
import vow.Verify
import vow.syntax.Parser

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

  private val libraries =
    List(classOf[Option[?]], classOf[scala.deriving.Mirror]).map(library).mkString(
      File.pathSeparator
    )

  private def compile(files: List[String], output: Path): Unit =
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

  private def run(
      command: Seq[String],
      standalone: Boolean = false,
      expectFailure: Boolean = false
  ): String =
    val builder = new ProcessBuilder(command.asJava)
    val _ = if expectFailure then builder.redirectErrorStream(true)
    else builder.redirectError(ProcessBuilder.Redirect.INHERIT)
    if standalone then
      builder.environment().clear()
      val _ = builder.environment().put("PATH", "/nonexistent")
    val process = builder.start()
    val result  = new String(process.getInputStream.readAllBytes(), StandardCharsets.UTF_8)
    val status  = process.waitFor()
    if expectFailure then assertNotEquals(status, 0, result)
    else assertEquals(status, 0, s"${command.head} failed:\n$result")
    result.trim

  final private case class Upgrade(previous: Path, file: Path, module: ScalaTarget.Module)
  final private case class Fixture(
      file: Path,
      checked: Verify.Checked,
      upgrade: Option[Upgrade] = None
  ):
    val version: Int               = checked.plan.version
    val identity: (String, String) = (checked.plan.module.text, checked.plan.process)

  private def latest(
      inputs: List[String],
      folder: Path,
      mappings: List[Path] = Nil
  ): List[Fixture] =
    val upgrades = mappings.map: path =>
      val spec = Parser.migration(Files.readString(path)).fold(
        errors => fail(errors.mkString(", ")),
        identity
      )
      val key = ((spec.module.text, spec.process.text), spec.previous.text, spec.current.text)
      key -> (path, spec)
    val byVersion = scala.collection.mutable.Map.from(upgrades)
    assertEquals(byVersion.size, upgrades.size, "Duplicate migration")
    val cases = inputs.zipWithIndex.map: (input, index) =>
      val file    = Files.writeString(folder.resolve(s"$index.vow"), input)
      val checked = Samples.check(input).fold(errors => fail(errors.mkString(", ")), identity)
      assert(checked.proved, checked.unresolved)
      nativeCompiler.foreach: vow =>
        val _ = run(List(vow, "check", file.toString), standalone = true)
      Fixture(file, checked)

    val result = cases.groupBy(_.identity).toList.sortBy(_._1).map: (key, versions) =>
      val ordered = versions.sortBy(_.version)
      assertEquals(ordered.map(_.version).distinct.size, ordered.size, s"Duplicate version of $key")
      ordered.tail.foldLeft(ordered.head) { (before, after) =>
        val mapping = byVersion.remove((key, before.version.toString, after.version.toString))
        nativeCompiler.foreach: vow =>
          val options = mapping.toList.flatMap((file, _) => List("--migration", file.toString))
          val _ = run(
            List(vow, "diff", before.file.toString, after.file.toString) ++ options,
            standalone = true
          )
        val upgrade = mapping.map: (path, spec) =>
          val verified = Migration.check(before.checked, after.checked, spec, Verify.DefaultBudget)
            .fold(errors => fail(errors.mkString(", ")), identity)
          Upgrade(before.file, path, verified.converter.getOrElse(fail(verified.report.render)))
        after.copy(upgrade = upgrade)
      }
    assert(byVersion.isEmpty, s"No adjacent fixtures for ${byVersion.keys}")
    result

  private def generate(fixture: Fixture): List[String] =
    // Different modules can declare the same process name.
    val output =
      Files.createDirectory(fixture.file.resolveSibling(fixture.file.getFileName.toString + ".out"))
    val input = fixture.file.toString
    val targets = List(
      List("build", input)      -> ScalaTarget.emit(fixture.checked, false),
      List("emit-tests", input) -> ScalaChecks.emit(fixture.checked, Verify.DefaultBudget)
    ) ++ fixture.upgrade.toList.map: upgrade =>
      List("emit-migration", upgrade.previous.toString, input, upgrade.file.toString) -> Right(
        upgrade.module
      )
    targets.map: (command, result) =>
      val module = result.fold(errors => fail(errors.mkString(", ")), identity)
      List("java.", "javax.", "scala.jdk.", ".read(", "def from(").foreach: forbidden =>
        assert(!module.source.contains(forbidden), s"${module.filename} contains $forbidden")
      val file = output.resolve(module.filename)
      nativeCompiler match
        case Some(vow) =>
          val _ = run(
            (vow :: command) ++ List("--out", output.toString),
            standalone = true
          )
          assertEquals(Files.readString(file), module.source)
        case None =>
          val _ = Files.writeString(file, module.source)
      file.toString

  private def testApps(folder: Path, demos: List[Path], fixtures: List[Fixture]): List[String] =
    val callers = demos.sortBy(_.getFileName.toString) :+ resources.resolve("GeneratedApi.scala")
    val calls = callers.map: app =>
      val name = app.getFileName.toString.stripSuffix(".scala")
      s"    $name.main(args)"
    val checks = fixtures.map: fixture =>
      val (module, process) = fixture.identity
      s"    vow.generated.$module.${process}DecisionChecks.verify()"
    val entry = "object TestApps:\n  def main(args: Array[String]): Unit =\n" +
      (checks ++ calls).mkString("\n")
    val main = Files.writeString(folder.resolve("TestApps.scala"), entry)
    (main :: callers).map(_.toString)

  private def onJvm(folder: Path, main: String, expectFailure: Boolean = false): String =
    val java      = Path.of(sys.props("java.home"), "bin", "java").toString
    val classpath = folder.toString + File.pathSeparator + libraries
    run(List(java, "-cp", classpath, main), expectFailure = expectFailure)

  private def checkCallers(files: List[String], folder: Path): Unit =
    val expected = Files.readString(resources.resolve("TestApps.expected")).trim
    compile(files, folder)
    assertEquals(onJvm(folder, "TestApps"), expected)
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

  test("the emitted checks reject a compiled module with two requests reversed"):
    Samples.scratch.use: folder =>
      Samples.read(resources.resolve("ordered.vow").toString).flatMap: input =>
        IO.blocking:
          val fixture  = latest(List(input), folder).head
          val files    = generate(fixture)
          val decision = Path.of(files.head)
          val source   = Files.readString(decision)
          val left     = "Request.Log_Entry(saved.left)"
          val right    = "Request.Log_Entry(saved.right)"
          val broken   = source.replace(s"$left, $right", s"$right, $left")
          assertNotEquals(broken, source)
          val _ = Files.writeString(decision, broken)
          compile(files, folder)
          val failure =
            onJvm(folder, "vow.generated.Test.Order.PairDecisionChecks", expectFailure = true)
          List(
            "Held(1,2)",
            "Command_Finish",
            "expected Commit(Closed,List(Log_Entry(1), Log_Entry(2)))",
            "got Commit(Closed,List(Log_Entry(2), Log_Entry(1)))"
          ).foreach: part =>
            assert(failure.contains(part), failure)

  test("compile checked decisions and run the test applications"):
    Samples.scratch.use: folder =>
      Samples.corpus.flatMap: corpus =>
        IO.blocking:
          assertEquals(corpus.size, 19)
          val examples = Using.resource(Files.walk(Path.of("examples"))): stream =>
            stream.iterator().asScala.filter(p => Files.isRegularFile(p)).toList
          val demos      = examples.filter(_.toString.endsWith("Demo.scala"))
          val extras     = Using.resource(Files.list(resources))(_.iterator().asScala.toList)
          val specs      = (examples ++ extras).filter(_.toString.endsWith(".vow"))
          val migrations = (examples ++ extras).filter(_.toString.endsWith(".migration"))
          val inputs     = specs.map(p => Files.readString(p)) ++ corpus
          val fixtures   = latest(inputs, folder, migrations)
          val files      = fixtures.flatMap(generate)
          checkCallers(testApps(folder, demos, fixtures) ++ files, folder)
