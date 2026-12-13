package vowfox.testgen

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.codegen.Emit
import vowfox.codegen.openapi.OpenApi
import vowfox.parser.testutil.SpecFixtures
import vowfox.profile.Annotate

import java.nio.file.Files
import java.nio.file.Paths

class NestedRequestTest extends CatsEffectSuite:

  List(true, false).foreach: explicit =>
    test(s"AddLineItem binds the parent once in every target with explicit route = $explicit"):
      for
        spec <- IO.blocking(Files.readString(Paths.get("fixtures/spec/ecommerce.spec")))
        source = if explicit then spec
                 else spec.linesIterator.filterNot(_.trim.startsWith("AddLineItem.")).mkString("\n")
        ir <- SpecFixtures.buildFromSource("ecommerce", source)
      yield
        val path = "/orders/{order_id}/items"
        for target <- List("go-chi", "python-fastapi", "ts-express") do
          val service = Annotate.buildProfiledService(ir, s"$target-postgres")
          val op = service.operations.find(_.operationName == "AddLineItem").getOrElse(fail(
            "operation missing"
          ))
          val post =
            OpenApi.buildOpenApiDocument(service).paths(path).post.getOrElse(fail("POST missing"))
          val params = post.parameters.toList.flatten.map(p => (p.name, p.in, p.required))
          assertEquals(params, List(("order_id", "path", true)))
          val body =
            post.requestBody.getOrElse(fail("body missing")).content("application/json").schema
          assertEquals(body.properties.map(_.keySet), Some(Set("sku", "quantity")), body.toString)
          val files = Emit.emitProject(service).map(f => f.path -> f.content).toMap
          val request = target match
            case "go-chi" =>
              assert(files("cmd/server/main.go").contains(
                s"""r.Post("$path", orderHandler.AddLineItem)"""
              ))
              assert(files("internal/handlers/orders.go").contains(
                "AddLineItem(r.Context(), orderId, body)"
              ))
              GoRender.requestCall(op, identity)
            case "python-fastapi" =>
              val router = files("app/routers/orders.py")
              assert(router.contains(s"""@router.post("$path", status_code=201)"""))
              assert(router.contains("svc.add_line_item(order_id, body)"))
              TestFormat.requestCallExpr(op)
            case _ =>
              val router = files("src/routes/orders.ts")
              assert(router.contains("/orders/:orderId/items"))
              assert(router.contains("service.addLineItem(orderId, body)"))
              TsRender.requestCall(op, identity)
          assert(request.contains("/orders/") && request.contains("/items"), request)
          assertEquals(request.split("order_id", -1).length, 2, request)
          assert(request.contains("sku") && request.contains("quantity"), request)
