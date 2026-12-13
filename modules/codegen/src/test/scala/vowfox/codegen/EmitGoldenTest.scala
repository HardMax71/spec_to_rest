package vowfox.codegen

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.codegen.testutil.SpecFixtures
import vowfox.profile.Chi
import vowfox.profile.DatabaseId
import vowfox.profile.Express
import vowfox.profile.Fastapi
import vowfox.profile.LanguageId
import vowfox.profile.TargetKey

import java.nio.file.Files
import java.nio.file.Path
import scala.jdk.CollectionConverters.*
import scala.util.Using

class EmitGoldenTest extends CatsEffectSuite:

  private val targets =
    for
      (language, framework) <- List(
                                 LanguageId.Go     -> Chi.id,
                                 LanguageId.Ts     -> Express.id,
                                 LanguageId.Python -> Fastapi.id
                               )
      db <- DatabaseId.values
    yield TargetKey(language, framework, db)

  targets.foreach: target =>
    test(s"emitProject for ${target.slug} matches the checked-in url_shortener golden"):
      val root = Path.of("fixtures/golden/codegen", target.segments*).resolve("url_shortener")
      for
        profiled <- SpecFixtures.loadProfiled("url_shortener", target.slug)
        expected <- IO.blocking(readGolden(root))
      yield
        val emitted = Emit.emitProject(profiled)
        val files   = emitted.map(f => f.path -> f.content).toMap
        assert(expected.nonEmpty, s"no golden tree at $root")
        assertEquals(files.size, emitted.size, "emitter produced duplicate file paths")
        assertEquals(files.keySet, expected.keySet)
        expected.toList.sortBy(_._1).foreach: (path, want) =>
          assertEquals(normalized(path, files(path)), normalized(path, want), path)

  private def normalized(path: String, contents: String): String =
    // Alembic writes the current date when emitting a migration.
    if path.startsWith("alembic/versions/") then
      contents.replaceAll("(?m)^Create Date: .*$", "Create Date: <date>")
    else contents

  private def readGolden(root: Path): Map[String, String] =
    Using.resource(Files.walk(root)): stream =>
      stream.iterator.asScala
        .filter(Files.isRegularFile(_))
        .map(p => root.relativize(p).toString.replace('\\', '/') -> Files.readString(p))
        .toMap
