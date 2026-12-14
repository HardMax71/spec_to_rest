package vowfox.codegen

import cats.effect.IO
import cats.syntax.all.*
import munit.CatsEffectSuite
import vowfox.codegen.openapi.OpenApi
import vowfox.codegen.testutil.SpecFixtures
import vowfox.convention.Validate
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.Annotate

import java.nio.file.Files
import java.nio.file.Path

class GuardStatusTest extends CatsEffectSuite:
  private def fixture(rules: String): IO[ServiceIRFull] =
    IO.blocking(Files.readString(Path.of("fixtures/runtime/lending.spec"))).flatMap: source =>
      SpecFixtures.buildFromSource(
        "guarded",
        source.replace("conventions {", s"conventions {\n$rules\n")
      )

  private val overrides = """
    Lookup.http_status_failure "missing" = 410
    Reserve.http_status_failure "missing" = 410
    Reserve.http_status_failure "conflict" = 423
  """

  test("invalid overrides cannot shadow credentials, request validation or another domain rule"):
    List(
      "Reserve.http_status_failure = 410",
      """Reserve.http_status_failure "denied" = 410""",
      """Reserve.http_status_failure "missing" = 401""",
      """Reserve.http_status_failure "conflict" = 422""",
      overrides + """Reserve.http_status_failure "missing" = 404"""
    ).traverse_ : rule =>
      fixture(rule).map: ir =>
        assert(Validate.validateConventions(svcConventions(ir), ir).nonEmpty, rule)

  List(
    ("go-chi", DafnyKernel.GoDefaultPackagePath, "kernel.go"),
    ("ts-express", DafnyKernel.JsDefaultPackagePath, "kernel.js"),
    ("python-fastapi", DafnyKernel.PythonDefaultPackagePath, "module_.py")
  ).foreach: (target, path, file) =>
    test(s"$target checks row membership before reporting the remaining Reserve conflict"):
      fixture(overrides).map: ir =>
        assertEquals(Validate.validateConventions(svcConventions(ir), ir), Nil)
        val base    = Annotate.buildProfiledService(ir, s"$target-sqlite")
        val profile = Annotate.attachDafnyMethods(base, Map("Reserve" -> "Reserve"))
        val kernel =
          DafnyKernel(path, Map(file -> ""), List(OperationBinding("Reserve", "Reserve")))
        val emitted = Emit.emitProject(profile, EmitOptions(dafnyKernel = Some(kernel)))
        val service = emitted.find(_.content.contains("RequiresReserve(")).getOrElse(fail(
          "missing checked method"
        )).content
        assert(service.indexOf("HasKeysReserve(") > service.indexOf("RequiresReserve("), service)
        val routes   = OpenApi.buildOpenApiDocument(profile).paths
        val unbound  = EmitShared.Routes(EmitOptions())
        val direct   = unbound.emitted(Annotate.attachDafnyMethods(base, Map("Lookup" -> "Lookup")))
        val fallback = OpenApi.buildOpenApiDocument(direct).paths("/books/{book_id}").get
        assert(fallback.exists(r =>
          r.responses.contains("410") && !r.responses.contains("423") &&
            !r.responses.contains("409")
        ))
        val read = routes("/books/{book_id}").get.getOrElse(fail("missing read route"))
        assert(read.responses.contains("410") && !read.responses.contains("404"), read)
        val reserve =
          routes("/books/{book_id}/reserve").post.getOrElse(fail("missing create route"))
        assert(Set("410", "423").subsetOf(reserve.responses.keySet), reserve)
        assert(!reserve.responses.contains("409"), reserve)
        val rendered = emitted.filterNot(_.path.endsWith(".yaml")).map(_.content).mkString("\n")
        assert(rendered.contains("410") && rendered.contains("423"))
        assert(!rendered.contains("precondition failed: permitted("))

    test(
      s"$target maps an unrecognized comparison to the configured conflict without printing operands"
    ):
      val source = """service Counter {
        |  state { books: Int }
        |  operation Reserve {
        |    requires: books > 0
        |    ensures: books' = books - 1
        |  }
        |  conventions { Reserve.http_status_failure "conflict" = 423 }
        |}""".stripMargin
      SpecFixtures.buildFromSource("scalar", source).map: ir =>
        val profile = Annotate.buildProfiledService(ir, s"$target-sqlite")
        val project = Emit.emitProject(profile)
        val response = project.find(f =>
          f.content.contains("precondition failed") && f.content.contains("423")
        ).getOrElse(fail(
          "missing conflict"
        ))
        assert(response.content.contains("423"), response.path)
        assert(!response.content.contains("precondition failed: books"))
        val paths = OpenApi.buildOpenApiDocument(profile).paths
        assert(
          paths.values.exists(p =>
            List(p.post, p.put, p.patch, p.get, p.delete).flatten.exists(operation =>
              operation.responses.contains("423")
            )
          ),
          paths
        )
