package vowfox.convention

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.ir.HttpMethods
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.parser.testutil.SpecFixtures

import java.nio.file.Files
import java.nio.file.Paths

class ChildCreationTest extends CatsEffectSuite:

  List(None, Some("/cart/{order_id}/lines")).foreach: path =>
    test(s"ecommerce AddLineItem derives its parent binding with override $path"):
      for
        spec     <- IO.blocking(Files.readString(Paths.get("fixtures/spec/ecommerce.spec")))
        automatic = spec.linesIterator.filterNot(_.trim.startsWith("AddLineItem.")).mkString("\n")
        source = path.fold(automatic)(p =>
                   automatic.replace(
                     "conventions {",
                     s"""conventions {
              AddLineItem.http_path = "$p"
              AddLineItem.http_method = "PUT"
              AddLineItem.http_status_success = 200"""
                   )
                 )
        ir <- SpecFixtures.buildFromSource("nested", source)
      yield
        val cs = Classify.classifyOperations(ir)
        val c = cs.find(c => classificationOperationName(c) == "AddLineItem").getOrElse(fail(
          "missing classification"
        ))
        val endpoint = Path.deriveEndpoints(List(c), ir).head
        assertEquals(classificationMatchedRule(c), "M6", c.toString)
        assertEquals(classificationTargetEntity(c), Some("Order"))
        assertEquals(endpoint.path, path.getOrElse("/orders/{order_id}/items"))
        assertEquals(HttpMethods.upper(endpoint.method), if path.isDefined then "PUT" else "POST")
        assertEquals(endpoint.successStatus, if path.isDefined then 200 else 201)
        assertEquals(endpoint.pathParams.map(_.name), List("order_id"))
        assertEquals(endpoint.bodyParams.map(_.name), List("sku", "quantity"))
        assertEquals(Validate.validateRoutes(ir), Nil)

  private def check(extra: String, second: String, explicit: String = "") =
    val source = s"""service Library {
                    |  entity Book { shelf_id: Int }
                    |  type Volume = Book
                    |  entity Shelf { id: Int books: Set[Volume] holds: Set[Book] }
                    |  state { shelves: Int -> lone Shelf }
                    |  operation Add {
                    |    input: shelf_id: Int
                    |    output: shelf: Shelf
                    |    requires: shelf_id in shelves
                    |    ensures:
                    |      let book = Book { shelf_id = shelf_id } in
                    |        shelf = pre(shelves)[shelf_id] with {
                    |          books = pre(shelves)[shelf_id].books + {book}$second
                    |        }
                    |      shelves' = pre(shelves) + {shelf_id -> shelf}
                    |  }
                    |  $extra
                    |  $explicit
                    |}""".stripMargin
    SpecFixtures.buildFromSource("nested", source)

  test("two updated collections need an explicit route"):
    val second = ", holds = pre(shelves)[shelf_id].holds + {book}"
    for
      ambiguous <- check("", second)
      explicit <-
        check("", second, """conventions { Add.http_path = "/shelves/{shelf_id}/books" }""")
    yield
      assert(Classify.classifyOperations(ambiguous).forall(c =>
        classificationMatchedRule(c) != "M6"
      ))
      assert(Validate.validateRoutes(ambiguous).exists(d =>
        d.level == DiagnosticLevel.Warning && d.message.contains("ambiguous")
      ))
      assertEquals(Validate.validateRoutes(explicit), Nil)

  test("a collection of aliases to the constructed entity still selects M6"):
    check("", "").map: ir =>
      assertEquals(Classify.classifyOperations(ir).map(classificationMatchedRule), List("M6"))

  test("a competing route with a differently named placeholder is still a collision"):
    val other = """operation Import { input: id: Int }"""
    val rule = """conventions {
                 |  Import.http_method = "POST"
                 |  Import.http_path = "/shelves/{id}/books"
                 |}""".stripMargin
    check(other, "", rule).map: ir =>
      val errors = Validate.validateRoutes(ir)
      assert(
        errors.exists(d =>
          d.level == DiagnosticLevel.Error && d.message.contains("conflicts with Import")
        ),
        errors.toString
      )

  test("moving an existing child between entities is not child creation"):
    val source = """service Library {
                   |  entity Book { id: Int }
                   |  entity Shelf { books: Set[Book] }
                   |  entity Cart { books: Set[Book] }
                   |  state { shelves: Int -> lone Shelf carts: Int -> lone Cart }
                   |  operation Transfer {
                   |    input: src: Int, dst: Int, book: Book
                   |    requires: src in shelves and dst in carts
                   |    ensures:
                   |      shelves' = pre(shelves) + {src -> pre(shelves)[src] with {
                   |        books = pre(shelves)[src].books - {book}
                   |      }}
                   |      carts' = pre(carts) + {dst -> pre(carts)[dst] with {
                   |        books = pre(carts)[dst].books + {book}
                   |      }}
                   |  }
                   |}""".stripMargin
    SpecFixtures.buildFromSource("transfer", source).map: ir =>
      assert(Classify.classifyOperations(ir).forall(c => classificationMatchedRule(c) != "M6"))
