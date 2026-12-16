package vow.driver

import cats.effect.IO
import cats.syntax.all.*
import munit.CatsEffectSuite
import vow.Migration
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
    // This test also compiles and links the generated applications on cold CI runners.
    12.minutes

  private val resources        = Path.of("modules/driver/src/test/resources")
  private val routing          = resources.resolve("routing/flow.vow").toString
  private val packagedCompiler = sys.props.get("vow.package")

  private def library(cls: Class[?]): String =
    Path.of(cls.getProtectionDomain.getCodeSource.getLocation.toURI).toString

  private val libraries =
    List(classOf[Option[?]], classOf[scala.deriving.Mirror]).map(library).mkString(
      File.pathSeparator
    )

  private val warnings = List("-deprecation", "-feature", "-Wunused:all", "-Werror")

  private def compile(files: List[String], output: Path): Unit =
    val options = List(
      "-d",
      output.toString,
      "-classpath",
      libraries,
      "-Yexplicit-nulls",
      "-language:strictEquality",
      "-color:never"
    )
    val result = dotty.tools.dotc.Main.process((options ++ warnings ++ files).toArray)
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

  final private case class Upgrade(previous: Path, file: Path, generated: ScalaTarget.Generated)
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
      mappings: List[Path] = Nil,
      sources: List[Fixture] = Nil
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
    val raw = inputs.zipWithIndex.map: (input, index) =>
      Files.writeString(folder.resolve(s"$index.vow"), input)
    val localFixtures = raw.map: file =>
      val checked = Workspace.open(file.toString).checked(Verify.DefaultBudget)
        .fold(response => fail(response.ascii), identity)
      Fixture(file, checked)
    val cases = localFixtures ++ sources
    cases.foreach: fixture =>
      val file    = fixture.file
      val checked = fixture.checked
      assert(checked.proved, checked.unresolved)
      packagedCompiler.foreach: vow =>
        val _ = run(List(vow, "check", file.toString), standalone = true)
        if checked.replays.examples.nonEmpty || checked.replays.journals.nonEmpty then
          val result = run(List(vow, "run", file.toString), standalone = true)
          (checked.replays.examples.map(_.label) ++ checked.replays.journals.map(_.label)).foreach(
            label =>
              assert(result.contains(label), result)
          )

    val result = cases.groupBy(_.identity).toList.sortBy((key, _) => key).map: (key, versions) =>
      val ordered = versions.sortBy(_.version)
      assertEquals(ordered.map(_.version).distinct.size, ordered.size, s"Duplicate version of $key")
      ordered.tail.foldLeft(ordered.head) { (before, after) =>
        val mapping = byVersion.remove((key, before.version.toString, after.version.toString))
        packagedCompiler.foreach: vow =>
          val options = mapping.toList.flatMap((file, _) => List("--migration", file.toString))
          val _ = run(
            List(vow, "diff", before.file.toString, after.file.toString) ++ options,
            standalone = true
          )
        val upgrade = mapping.map: (path, spec) =>
          val verified = Migration.check(before.checked, after.checked, spec, Verify.DefaultBudget)
            .fold(errors => fail(errors.mkString(", ")), identity)
          val generated =
            verified.generate(Verify.DefaultBudget).fold(p => fail(p.message), identity)
          Upgrade(before.file, path, generated.getOrElse(fail(verified.report.render)))
        after.copy(upgrade = upgrade)
      }
    assert(byVersion.isEmpty, s"No adjacent fixtures for ${byVersion.keys}")
    result

  private def generate(fixture: Fixture, folder: Path, selector: Boolean = false): List[String] =
    val output = Files.createTempDirectory(folder, "generated-")
    val input  = fixture.file.toString
    val decision = ScalaTarget.build(fixture.checked, Verify.DefaultBudget, selector)
      .fold(errors => fail(errors.mkString(", ")), identity)
    val build = List("build", input) ++ Option.when(selector)("--proof")
    val targets = List(build -> decision) ++ fixture.upgrade.toList.map: upgrade =>
      List("emit-migration", upgrade.previous.toString, input, upgrade.file.toString) -> upgrade.generated
    targets.flatMap: (command, generated) =>
      packagedCompiler.foreach: vow =>
        val _ = run((vow :: command) ++ List("--out", output.toString), standalone = true)
      generated.files.map: module =>
        List("java.", "javax.", "scala.jdk.", ".read(", "def from(").foreach: forbidden =>
          assert(!module.source.contains(forbidden), s"${module.filename} contains $forbidden")
        val file = output.resolve(module.filename)
        if packagedCompiler.isDefined then assertEquals(Files.readString(file), module.source)
        else
          val _ = Files.writeString(file, module.source)
        file.toString

  private def testApps(folder: Path, demos: List[Path], fixtures: List[Fixture]): List[String] =
    val callers = demos.sortBy(_.getFileName.toString) ++ List(
      "GeneratedApi.scala",
      "FlowApi.scala"
    ).map(resources.resolve(_))
    val calls = callers.map: app =>
      val name = app.getFileName.toString.stripSuffix(".scala")
      s"    $name.main(args)"
    val checks = fixtures.flatMap: fixture =>
      val (module, process) = fixture.identity
      val suites = (process + "DecisionChecks") :: fixture.upgrade.toList.map(
        _.generated.checks.filename.stripSuffix(".scala")
      )
      suites.map(name => s"    vow.generated.$module.$name.verify()")
    val entry = "object TestApps:\n  def main(args: Array[String]): Unit =\n" +
      (checks ++ calls).mkString("\n")
    val main = Files.writeString(folder.resolve("TestApps.scala"), entry)
    (main :: callers).map(_.toString)

  private def onJvm(folder: Path, main: String, expectFailure: Boolean = false): String =
    val java      = Path.of(sys.props("java.home"), "bin", "java").toString
    val classpath = folder.toString + File.pathSeparator + libraries
    run(List(java, "-cp", classpath, main), expectFailure = expectFailure)

  final private case class Selector(binding: String, check: String, obj: String)

  private def linkSelector(test: Path, index: Int): Selector =
    val name     = test.getFileName.toString.stripSuffix("Checks.scala")
    val assembly = test.resolveSibling(name + ".S")
    val symbol = Files.readString(assembly).linesIterator.collectFirst:
      case s"#define SELECT vow_$id" => "vow_" + id
    .getOrElse(fail(s"Missing selector symbol in $assembly"))
    val namespace = Files.readString(test).linesIterator.collectFirst:
      case s"package $path" => path
    .getOrElse(fail(s"Missing package in $test"))
    val binding = s"""  @name("$symbol")
      |  def select$index(bits: Ptr[Byte]): Int = extern""".stripMargin
    val check = s"""    $namespace.${name}Checks.verifyWith: (previous, input) =>
      |      $namespace.$name.decideWith(previous, input)(bits => Selectors.select$index(bits.at(0)))
      |        .getOrElse(sys.error(s"Native selector $symbol failed for $$previous / $$input"))""".stripMargin
    val obj = test.resolveSibling(name + ".o").toString
    val _   = run(List("clang", "-c", assembly.toString, "-o", obj))
    Selector(binding, check, obj)

  private def checkCallers(files: List[String], folder: Path): Unit =
    val expected = Files.readString(resources.resolve("TestApps.expected")).trim
    compile(files, folder)
    assertEquals(onJvm(folder, "TestApps"), expected)
    packagedCompiler.foreach: _ =>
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
        "NativeApps",
        "-o",
        exe
      )
      val selectors = files.filter(_.endsWith("DecisionChecks.scala")).zipWithIndex.map:
        (file, index) => linkSelector(Path.of(file), index)
      assert(selectors.nonEmpty)
      val source = s"""import scala.scalanative.unsafe.*
         |
         |@extern object Selectors:
         |${selectors.map(_.binding).mkString("\n")}
         |
         |object NativeApps:
         |  def main(args: Array[String]): Unit =
         |    TestApps.main(args)
         |${selectors.map(_.check).mkString("\n")}
         |""".stripMargin
      val main    = Files.writeString(folder.resolve("NativeApps.scala"), source)
      val linking = selectors.flatMap(selector => List("--native-linking", selector.obj))
      val _       = run(options ++ warnings ++ linking ++ files :+ main.toString)
      assertEquals(run(List(exe), standalone = true), expected)

  private def checkCorruption(
      folder: Path,
      input: String,
      module: String,
      process: String,
      named: String,
      edit: String => String,
      expected: List[String]
  ): Unit =
    val spec = Files.writeString(
      folder.resolve("test.vow"),
      s"edition 1 module $module version 1 -> 2 process $process {}"
    )
    val versions = List(input, input.replace("version 1", "version 2"))
    val fixture  = latest(versions, folder, List(spec)).head
    val files    = generate(fixture, folder)
    files.filter(_.endsWith("Checks.scala")).foreach: path =>
      assert(Files.readString(Path.of(path)).contains(named))
    val decision = Path.of(files.head)
    val source   = Files.readString(decision)
    val broken   = edit(source)
    assertNotEquals(broken, source)
    val _ = Files.writeString(decision, broken)
    compile(files, folder)
    List("DecisionChecks", "MigrationV1ToV2Checks").foreach: suite =>
      val failure = onJvm(folder, s"vow.generated.$module.$process$suite", expectFailure = true)
      expected.foreach(part => assert(failure.contains(part), failure))
      assert(!failure.contains("|  |"), failure)

  test("the generated suite detects a host adapter that drops outgoing work"):
    Samples.scratch.use: folder =>
      val input = resources.resolve("ordered.vow")
      Main.execute(List("build", input.toString, "--out", folder.toString)).flatMap: result =>
        IO.blocking:
          assertEquals(result.status, 0, result)
          val adapter = """import vow.generated.Test.Order.PairDecision as D
            |import vow.generated.Test.Order.PairDecisionChecks
            |
            |object Adapter:
            |  def main(args: Array[String]): Unit =
            |    PairDecisionChecks.verifyWith: (previous, input) =>
            |      D.decide(previous, input) match
            |        case D.Decision.Commit(next, _) => D.Decision.Commit(next, Nil)
            |        case rejected => rejected
            |""".stripMargin
          val main = Files.writeString(folder.resolve("Adapter.scala"), adapter)
          val files =
            List("PairDecision.scala", "PairDecisionChecks.scala").map(folder.resolve(_).toString)
          compile(main.toString :: files, folder)
          val failure = onJvm(folder, "Adapter", expectFailure = true)
          assert(failure.contains("Command_Finish"), failure)
          assert(failure.contains("expected Commit(Closed,List(Log_Entry("), failure)
          assert(failure.contains("got Commit(Closed,List())"), failure)

  test("the emitted checks reject a compiled module with two requests reversed"):
    Samples.scratch.use: folder =>
      Samples.read(resources.resolve("ordered.vow").toString).flatMap: input =>
        IO.blocking:
          val owner = input + """
            |expect WaitingPair {
            |  in Held(left = 2, right = 3)
            |  Command.Finish -> Closed emit Log.Entry(item = 2) emit Log.Entry(item = 3)
            |}""".stripMargin
          val left  = "Request.Log_Entry(saved.left)"
          val right = "Request.Log_Entry(saved.right)"
          checkCorruption(
            folder,
            owner,
            "Test.Order",
            "Pair",
            "WaitingPair step 1",
            _.replace(s"$left, $right", s"$right, $left"),
            List(
              "Held(1,2)",
              "Command_Finish",
              "expected Commit(Closed,List(Log_Entry(1), Log_Entry(2)))",
              "got Commit(Closed,List(Log_Entry(2), Log_Entry(1)))"
            )
          )

  test("decision and migration suites detect an omitted pending commitment"):
    Samples.scratch.use: folder =>
      Samples.read(resources.resolve("commitments.vow").toString).flatMap: input =>
        IO.blocking:
          checkCorruption(
            folder,
            input,
            "Test.Parallel",
            "Parallel",
            "OneAtATime step 1",
            _.replace(
              "Commitment.Send(saved.id), Commitment.Save(saved.id)",
              "Commitment.Send(saved.id)"
            ),
            List("commitments on Some(Both(", "expected List(Send(", "Save(", "got List(Send(")
          )

  test("the emitted checks detect a correction that credits the wrong quantity"):
    Samples.scratch.use: folder =>
      Samples.read("examples/printing/v1.vow").flatMap: input =>
        IO.blocking:
          checkCorruption(
            folder,
            input,
            "Print.Jobs",
            "PrintRun",
            "Recount step 6",
            _.replace(
              "current.remaining.toLong + prior - amount",
              "current.remaining.toLong + prior - amount + 1"
            ),
            List("Recount step 6", "expected Commit", "got Commit")
          )

  test("migration checks catch a corrupted field in a request that no decision emits"):
    Samples.scratch.use: folder =>
      IO.blocking:
        val old = """edition 1 module Test.Pending version 1
                    |key Previous
                    |type Count = Int[1..7]
                    |source Input = Start
                    |sink Queue = Pair(left: Count, right: Count)
                    |process Job by Previous {
                    |  state Ready
                    |  start Input.Start -> Ready
                    |  otherwise reject Duplicate
                    |}""".stripMargin
        val next = old.replace("version 1", "version 2")
        val spec = Files.writeString(
          folder.resolve("pending.vow"),
          "edition 1 module Test.Pending version 1 -> 2 process Job {}"
        )
        val files = generate(latest(List(old, next), folder, List(spec)).head, folder)
        val converter = Path.of(
          files.find(_.endsWith("JobMigrationV1ToV2.scala")).getOrElse(fail("missing converter"))
        )
        val source = Files.readString(converter)
        val broken = source.replace("Current.Count(saved.left)", "Current.Count(saved.right)")
        assertNotEquals(broken, source)
        val _ = Files.writeString(converter, broken)
        compile(files, folder)
        val failure =
          onJvm(folder, "vow.generated.Test.Pending.JobMigrationV1ToV2Checks", expectFailure = true)
        List(
          "request Queue_Pair(7,1)",
          "expected Some(Queue_Pair(7,1))",
          "got Some(Queue_Pair(1,1))"
        ).foreach: part =>
          assert(failure.contains(part), failure)

  test("a same-version edit invalidates old checks and blocks the old converter"):
    Samples.scratch.use: folder =>
      Samples.read(resources.resolve("ordered.vow").toString).flatMap: input =>
        IO.blocking:
          val next = input.replace("version 1", "version 2")
          val spec = Files.writeString(
            folder.resolve("pair.vow"),
            "edition 1 module Test.Order version 1 -> 2 process Pair {}"
          )
          val fixture = latest(List(input, next), folder, List(spec)).head
          val files   = generate(fixture, folder)
          val edited = Samples.check(next + "\n// new revision").fold(
            errors => fail(errors.mkString(", ")),
            identity
          )
          val changed = ScalaTarget.build(edited, Verify.DefaultBudget).fold(
            errors => fail(errors.mkString(", ")),
            identity
          )
          val _ = Files.writeString(Path.of(files.head), changed.code.source)
          val probe = Files.writeString(
            folder.resolve("Mismatch.scala"),
            """import vow.generated.Test.Order.PairMigrationV1ToV2 as U
            |object Mismatch:
            |  def main(args: Array[String]): Unit =
            |    assert(U.state(U.Previous.State.Closed).isEmpty)
            |    assert(U.event(U.Previous.Event.Command_Finish).isEmpty)
            |""".stripMargin
          )
          compile(probe.toString :: files, folder)
          assertEquals(onJvm(folder, "Mismatch"), "")
          List("PairDecisionChecks", "PairMigrationV1ToV2Checks").foreach: suite =>
            val failure = onJvm(folder, s"vow.generated.Test.Order.$suite", expectFailure = true)
            assert(failure.contains("Decision source changed"), failure)

  test("flow aliases keep local keys distinct and disambiguate normalized port names"):
    Samples.scratch.use: folder =>
      val process = """edition 1 module Test.Job version 1
                      |key Order
                      |source A = BC(input: Order)
                      |source AB = C(input: Order)
                      |source Manual = Stop
                      |process Job by Order {
                      |  state Active(input: Order) | Done(isDone: Order)
                      |  start A.BC(input) -> Active(input)
                      |  in Active(input) {
                      |    on AB.C(input as ref) when input == ref -> Done(isDone = ref)
                      |    on Manual.Stop -> Done(isDone = input)
                      |  }
                      |  otherwise reject No
                      |}""".stripMargin
      val flow = """edition 1 flow Aliases {
                   |  use Job as Class, Other finish Done
                   |  offer Class.A.BC(input = @First)
                   |  offer Class.AB.C(input = @First)
                   |  offer Other.A.BC(input = @Last)
                   |  offer Other.AB.C(input = @Last)
                   |}""".stripMargin
      for
        path <- IO.blocking:
                  val _ = Files.writeString(folder.resolve("Job.vow"), process)
                  Files.writeString(folder.resolve("flow.vow"), flow)
        built <- Main.execute(List("build", path.toString, "--out", folder.toString))
        _ <- IO.blocking:
               assertEquals(built.status, 0, built)
               val output = folder.resolve("AliasesFlow.scala")
               val code   = Files.readString(output)
               assert(code.contains("opaque type ClassOrder"))
               assert(code.contains("opaque type OtherOrder"))
               assert(!code.contains("ManualStop"))
               val checks = folder.resolve("AliasesFlowChecks.scala")
               compile(List(output.toString, checks.toString), folder)
               val result = onJvm(folder, "vow.generated.flows.AliasesFlowChecks")
               assert(result.contains("transition samples"), result)
      yield ()

  test("flow checks identify a changed outgoing request and the input trace"):
    Samples.scratch.use: folder =>
      Main.execute(List("build", "examples/checkout/shop.vow", "--out", folder.toString)).flatMap:
        built =>
          IO.blocking:
            assertEquals(built.status, 0, built)
            val file   = folder.resolve("CheckoutFlow.scala")
            val checks = folder.resolve("CheckoutFlowChecks.scala")
            val code   = Files.readString(file)
            List(code, Files.readString(checks)).foreach: source =>
              assert(source.linesIterator.forall(_.length <= 100))
            assertEquals(code.linesIterator.count(_.contains("opaque type Order ")), 1)
            assert(code.contains("private enum Link"))
            assert(!code.contains("fromOrdinal"))
            val broken = code.replace("Request.WorkHold(", "Request.WorkCharge(")
            assertNotEquals(code, broken)
            val _ = Files.writeString(file, broken)
            compile(List(file.toString, checks.toString), folder)
            val message =
              onJvm(folder, "vow.generated.flows.CheckoutFlowChecks", expectFailure = true)
            List("DeskSubmit(@Blue)", "requests expected", "WorkHold", "WorkCharge").foreach:
              part =>
                assert(message.contains(part), message)

  private def flowUpgrades(folder: Path): IO[List[String]] =
    List(
      "examples/checkout/shop.vow"     -> "examples/checkout/record.vow",
      "examples/checkout/payments.vow" -> "examples/checkout/payments.vow",
      "examples/studio/batch.vow"      -> "examples/studio/batch.vow",
      "examples/appointments/room.vow" -> "examples/appointments/room.vow",
      routing                          -> routing
    ).flatTraverse: (a, b) =>
      Main.execute(List(
        "emit-migration",
        a,
        b,
        "--out",
        folder.toString
      )).map: result =>
        assertEquals(result.status, 0, result)
        result.text.linesIterator.collect { case s"BUILT $file" => file }.toList

  private def flows(folder: Path): IO[List[String]] =
    flowUpgrades(folder).flatMap: migrations =>
      List(
        "examples/archive/history.vow",
        "examples/receiving/stock.vow",
        "examples/appointments/room.vow",
        "examples/checkout/payments.vow",
        "examples/checkout/record.vow",
        "examples/checkout/instalments.vow",
        "examples/startups/agents/release.vow",
        "examples/startups/robotics/warehouse.vow",
        "examples/studio/batch.vow",
        routing
      )
        .flatTraverse: path =>
          Main.execute(List("build", path, "--out", folder.toString)).map: result =>
            assertEquals(result.status, 0, result)
            result.text.linesIterator.map(_.stripPrefix("BUILT ")).toList
        .map(_ ++ migrations)

  test("compile checked decisions and run the test applications"):
    Samples.scratch.use: folder =>
      (Samples.corpus, flows(folder)).tupled.flatMap: (corpus, generated) =>
        IO.blocking:
          assertEquals(corpus.size, 19)
          val examples = Using.resource(Files.walk(Path.of("examples"))): stream =>
            stream.iterator().asScala.filter(p => Files.isRegularFile(p)).toList
          val demos  = examples.filter(_.toString.endsWith("Demo.scala"))
          val extras = Using.resource(Files.list(resources))(_.iterator().asScala.toList)
          val sources = (examples ++ extras).filter(_.toString.endsWith(".vow")).groupBy(p =>
            Parser.kind(Files.readString(p))
          )
          val specs      = sources.getOrElse(Parser.Kind.Process, Nil)
          val migrations = sources.getOrElse(Parser.Kind.Migration, Nil)
          (demos, migrations, specs)
        .flatMap: (demos, migrations, specs) =>
          specs.traverse: file =>
            IO.blocking(Workspace.open(file.toString)).flatMap(_.verify(Verify.DefaultBudget).value)
              .map(_.fold(error => fail(error.ascii), program => Fixture(file, program.checked)))
          .flatMap: checked =>
            IO.blocking:
              val fixtures = latest(corpus, folder, migrations, checked)
              val files    = fixtures.flatMap(generate(_, folder, selector = true))
              generated.foreach: file =>
                Files.readString(Path.of(file)).linesIterator.zipWithIndex.foreach: (line, index) =>
                  assert(line.length <= 100, s"$file:${index + 1} exceeds 100 columns: $line")
              checkCallers(testApps(folder, demos, fixtures) ++ files ++ generated, folder)
