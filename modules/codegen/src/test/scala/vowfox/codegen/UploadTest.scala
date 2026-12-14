package vowfox.codegen

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.codegen.openapi.OpenApi
import vowfox.codegen.testutil.SpecFixtures
import vowfox.convention.Validate
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.Annotate

import java.nio.file.Files
import java.nio.file.Path

class UploadTest extends CatsEffectSuite:
  private def fixture =
    SpecFixtures.loadIR("uploads", "runtime")

  List("sqlite", "postgres").foreach: db =>
    test(s"$db binds file parts, ordinary fields and the multipart schema"):
      fixture.map: ir =>
        val profile = Annotate.buildProfiledService(ir, s"python-fastapi-$db")
        assertEquals(Validate.validateConventions(svcConventions(ir), ir), Nil)
        assertEquals(UploadSupport.unsupported(profile), None)
        val emitted = Emit.emitProject(profile).map(f => f.path -> f.content).toMap
        assert(emitted.contains("app/uploads.py"))
        assert(emitted("pyproject.toml").contains("python-multipart"))
        assert(emitted("pyproject.toml").contains("""requires-python = ">=3.11""""))
        assert(emitted("README.md").contains("Requires Python 3.11+"))
        assert(emitted("app/routers/scans.py").contains("await _create_scan_uploads.read(request)"))
        val post = OpenApi.buildOpenApiDocument(profile).paths("/scans").post
        assert(post.exists(r => Set("400", "413", "415", "422").subsetOf(r.responses.keySet)))
        val content = post.flatMap(_.requestBody).toList.flatMap(_.content).toMap
        assertEquals(content.keySet, Set("multipart/form-data"))
        val form = content("multipart/form-data")
        assert(form.encoding.exists(_("file").contentType == "application/pdf"))
        assertEquals(
          form.schema.required.toList.flatten.toSet,
          Set("file", "title", "pages", "extras")
        )
        val fields = form.schema.properties.toList.flatten.toMap
        assert(fields("file").format.contains("binary"))
        assert(fields("extras").items.flatMap(_.format).contains("binary"))
        assertEquals(fields("extras").maxItems, Some(4))

  test("invalid fields and media types produce source diagnostics"):
    val inputs = List("\"missing\"", "\"pages\"", "")
    for
      source <- IO.blocking(Files.readString(Path.of("fixtures/runtime/uploads.spec")))
      invalid = inputs.map(f => source.replace("upload \"file\"", s"upload $f")) :+
                  source.replace("application/pdf", "*/*")
      _ <- invalid.foldLeft(IO.unit): (previous, spec) =>
             previous *> SpecFixtures.buildFromSource("invalid-upload", spec).map: ir =>
               assert(Validate.validateConventions(svcConventions(ir), ir).nonEmpty)
    yield ()

  test("reject incompatible targets, keyed requests and mismatched storage"):
    fixture.map: ir =>
      List("go-chi-sqlite", "ts-express-postgres", "python-fastapi-mysql").foreach: target =>
        assert(UploadSupport.unsupported(Annotate.buildProfiledService(ir, target)).isDefined)
      val service = Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      val keyed   = service.copy(operations = service.operations.map(_.copy(idempotencyKey = true)))
      assert(UploadSupport.unsupported(keyed).isDefined)
      val wrong = service.copy(operations =
        service.operations.map(o =>
          o.copy(uploads = o.uploads.map(_.copy(cardinality = "many")))
        )
      )
      assert(UploadSupport.unsupported(wrong).isDefined)

  test("ordinary JSON services do not install the multipart parser"):
    SpecFixtures.loadProfiled("todo_list").map: service =>
      val files = Emit.emitProject(service)
      assert(!files.exists(_.path == "app/uploads.py"))
      assert(!files.exists(_.content.contains("python-multipart")))
