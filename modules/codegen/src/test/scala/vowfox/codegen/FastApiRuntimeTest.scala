package vowfox.codegen

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.codegen.testutil.SpecFixtures
import vowfox.profile.Annotate

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

class FastApiRuntimeTest extends CatsEffectSuite:
  override def munitIOTimeout: Duration =
    6.minutes

  private val fixtures = Path.of("fixtures/runtime")
  private val enabled = sys.env.get("GITHUB_JOB").contains("build-and-test") ||
    sys.env.get("VOWFOX_RUNTIME_TESTS").contains("true")

  private val cases = Using.resource(Files.list(fixtures)): paths =>
    paths.iterator.asScala.map(_.getFileName.toString).filter(_.endsWith(".spec"))
      .map(_.stripSuffix(".spec"))
      .filter(name => Files.isRegularFile(fixtures.resolve(s"$name.py"))).toList.sorted

  for
    name    <- cases
    dialect <- List("sqlite", "postgres")
  do
    test(s"FastAPI $name on $dialect"):
      assume(enabled, "Set VOWFOX_RUNTIME_TESTS=true to run generated Python projects")
      SpecFixtures.loadIR(name, "runtime").flatMap: ir =>
        val project =
          Emit.emitProject(Annotate.buildProfiledService(ir, s"python-fastapi-$dialect"))
        IO.blocking:
          val process = new ProcessBuilder(
            "python3",
            fixtures.resolve("fastapi_cases.py").toString,
            name,
            dialect
          )
            .redirectOutput(ProcessBuilder.Redirect.INHERIT).redirectError(
              ProcessBuilder.Redirect.INHERIT
            ).start()
          try
            Using.resource(new ZipOutputStream(process.getOutputStream)): zip =>
              project.foreach: file =>
                zip.putNextEntry(new ZipEntry(file.path))
                zip.write(file.content.getBytes(StandardCharsets.UTF_8))
                zip.closeEntry()
            assert(process.waitFor(5, TimeUnit.MINUTES), "FastAPI runtime test timed out")
            assertEquals(process.exitValue(), 0)
          finally
            if process.isAlive then
              val _ = process.destroyForcibly()
