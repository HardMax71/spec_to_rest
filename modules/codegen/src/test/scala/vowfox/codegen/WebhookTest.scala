package vowfox.codegen

import munit.CatsEffectSuite
import vowfox.codegen.openapi.OpenApi
import vowfox.codegen.testutil.SpecFixtures
import vowfox.convention.Validate
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.Annotate

class WebhookTest extends CatsEffectSuite:
  List("sqlite", "postgres").foreach: db =>
    test(s"$db publishes a signed event only when its create commits"):
      SpecFixtures.loadIR("hook_loans", "runtime").map: ir =>
        val profile = Annotate.buildProfiledService(ir, s"python-fastapi-$db")
        assertEquals(Validate.validateConventions(svcConventions(ir), ir), Nil)
        assertEquals(IdempotencySupport.unsupported(profile), None)
        val emitted = Emit.emitProject(profile).map(f => f.path -> f.content).toMap
        assert(emitted(".env.example").contains("WEBHOOK_URL="))
        assert(emitted(".env.example").contains("WEBHOOK_SECRET="))
        val migration = emitted("alembic/versions/001_initial_schema.py")
        assert(migration.contains("vowfox_subscriptions"))
        assert(migration.contains("vowfox_deliveries"))
        assert(emitted("app/main.py").contains("async with deliveries():"))
        assert(emitted("app/routers/admin.py").contains("DELETE FROM vowfox_deliveries"))
        assert(emitted("app/routers/loans.py").contains("await enqueue(session, claims,"))
        assert(!emitted("app/services/loan.py").contains("self._session.commit()"))
        val doc = OpenApi.buildOpenApiDocument(profile)
        assert(emitted("app/routers/admin.py").contains("DELETE FROM vowfox_subscriptions"))
        assert(
          doc.paths("/admin/reset").post.flatMap(_.description).exists(_.contains("subscriptions"))
        )
        val routes = doc.paths("/subscriptions/create_loan")
        assert(routes.put.exists(_.operationId == "webhook.subscribe.create_loan"))
        val owner = doc.paths("/loans").post.flatMap(_.security)
        assert(owner.nonEmpty)
        assertEquals(routes.put.flatMap(_.security), owner)
        assertEquals(routes.delete.flatMap(_.security), owner)
        val notification = doc.webhooks.flatMap(_.get("CreateLoan.succeeded")).flatMap(_.post)
        assert(notification.exists(_.responses.contains("2XX")))
        val ids =
          List(routes.put, routes.delete, notification, doc.paths("/loans").post).flatten.map(
            _.operationId
          )
        assertEquals(ids.distinct.size, 4)
        val headers = notification.flatMap(_.parameters).toList.flatten.map(_.name).toSet
        assertEquals(headers, Set("webhook-id", "webhook-timestamp", "webhook-signature"))

  test("unsupported targets and public subscriptions are rejected"):
    SpecFixtures.loadIR("hook_loans", "runtime").map: ir =>
      List("go-chi-sqlite", "ts-express-postgres", "python-fastapi-mysql").foreach: target =>
        assert(IdempotencySupport.unsupported(Annotate.buildProfiledService(ir, target)).isDefined)
      val profile = Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      val public  = profile.operations.map(_.copy(requiresAuth = Nil))
      assert(
        IdempotencySupport.unsupported(profile.copy(operations = public)).exists(_.contains("JWT"))
      )

  test("ordinary projects have no delivery queue or notification contract"):
    SpecFixtures.loadProfiled("todo_list").map: profile =>
      assert(OpenApi.buildOpenApiDocument(profile).webhooks.isEmpty)
      assert(!Emit.emitProject(profile).exists(_.path == "app/webhooks.py"))
