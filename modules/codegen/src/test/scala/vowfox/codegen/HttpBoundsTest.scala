package vowfox.codegen

import munit.CatsEffectSuite
import vowfox.codegen.openapi.OpenApi
import vowfox.codegen.testutil.SpecFixtures
import vowfox.profile.Annotate

class HttpBoundsTest extends CatsEffectSuite:
  private val source = """service Library {
    |  entity Book { id: Int title: String }
    |  state { books: Int -> lone Book }
    |  operation Reserve {
    |    input: book_id: Int, reader_id: Int
    |    output: book: Book
    |    requires: book_id in books
    |    ensures: book = books[book_id]
    |  }
    |  conventions {
    |    Reserve.http_method = "POST"
    |    Reserve.http_path = "/books/{book_id}/reserve"
    |  }
    |}""".stripMargin

  test("FastAPI path and request IDs carry the same bounds into validation and OpenAPI"):
    SpecFixtures.buildFromSource("ids", source).map: ir =>
      val service  = Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      val files    = Emit.emitProject(service).map(f => f.path -> f.content).toMap
      val doc      = OpenApi.buildOpenApiDocument(service)
      val endpoint = doc.paths("/books/{book_id}/reserve").post.getOrElse(fail("reserve"))
      val path =
        endpoint.parameters.toList.flatten.find(_.name == "book_id").getOrElse(fail("book_id"))
      val body   = endpoint.requestBody.getOrElse(fail("body")).content("application/json").schema
      val reader = body.properties.getOrElse(fail("properties"))("reader_id")
      List(path.schema, reader).foreach: schema =>
        assertEquals(schema.minimum, Some(Int.MinValue.toDouble))
        assertEquals(schema.maximum, Some(Int.MaxValue.toDouble))
      val bounds = s"ge=${Int.MinValue}, le=${Int.MaxValue}"
      assert(files("app/routers/books.py").contains(s"Path($bounds)"))
      assert(files("app/schemas/book.py").contains(s"reader_id: int = Field($bounds)"))
      assert(endpoint.responses.contains("400"))
      val validation = endpoint.responses("422").content.getOrElse(fail("validation response"))
      assertEquals(
        validation("application/json").schema.ref,
        Some("#/components/schemas/HTTPValidationError")
      )
      val details =
        doc.components.schemas("HTTPValidationError").properties.getOrElse(fail("detail"))
      assertEquals(details("detail").`type`, Some(List("array")))
      val fields = details("detail").items.flatMap(_.properties).getOrElse(fail("fields"))
      assertEquals(fields("loc").items.flatMap(_.`type`), Some(List("string", "integer")))
      List("msg", "type").foreach(name => assertEquals(fields(name).`type`, Some(List("string"))))

  test("a second path variable without a column does not inherit the primary key width"):
    val nested = source.replace("/reserve", "/reserve/{reader_id}")
    SpecFixtures.buildFromSource("nested", nested).map: ir =>
      val service = Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      val endpoint = OpenApi.buildOpenApiDocument(service).paths(
        "/books/{book_id}/reserve/{reader_id}"
      ).post.getOrElse(fail("reserve"))
      val bounds = endpoint.parameters.toList.flatten.map(p => p.name -> p.schema.maximum).toMap
      assertEquals(bounds("book_id"), Some(Int.MaxValue.toDouble))
      assertEquals(bounds("reader_id"), None)
      assertEquals(
        endpoint.parameters.toList.flatten.find(_.name == "reader_id").flatMap(_.schema.format),
        Some("int64")
      )
      val router =
        Emit.emitProject(service).find(_.path == "app/routers/books.py").getOrElse(fail("router"))
      assert(router.content.contains(
        s"reader_id: Annotated[int, Path(ge=${Long.MinValue}, le=${Long.MaxValue})]"
      ))
