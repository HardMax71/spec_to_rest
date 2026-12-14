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

class IdempotencyTest extends CatsEffectSuite:
  private def fixture =
    SpecFixtures.loadIR("keyed_loans", "runtime")

  List("sqlite", "postgres").foreach: db =>
    test(s"$db creates the replay table and puts both writes in the router transaction"):
      fixture.map: ir =>
        val service = Annotate.buildProfiledService(ir, s"python-fastapi-$db")
        assertEquals(Validate.validateConventions(svcConventions(ir), ir), Nil)
        assertEquals(IdempotencySupport.unsupported(service), None)
        val files     = Emit.emitProject(service).map(f => f.path -> f.content).toMap
        val migration = files("alembic/versions/001_initial_schema.py")
        assert(migration.contains("vowfox_idempotency"), migration)
        assert(migration.contains("scope_hash"))
        assert(migration.contains("idx_vowfox_idempotency_expires_at"))
        val replay = files("app/idempotency.py")
        assert(replay.contains("scope = _digest([issuer, subject, operation, key])"))
        assert(replay.contains("if previous != payload:"))
        assert(replay.contains("HTTPException(status_code=409"))
        val router = files("app/routers/loans.py")
        assertEquals(router.linesIterator.count(_.contains("await run_once(")), 2)
        assert(!files("app/services/loan.py").contains("self._session.commit()"))
        assert(files("app/routers/admin.py").contains("DELETE FROM vowfox_idempotency"))
        val routes = OpenApi.buildOpenApiDocument(service).paths.values.toList
        val keyed = routes.flatMap(r => r.post.toList ++ r.delete.toList).filter(r =>
          Set("create_loan", "delete_loan")(r.operationId)
        )
        assertEquals(keyed.size, 2)
        assert(keyed.find(_.operationId == "delete_loan").exists(_.responses.contains("410")))
        assert(router.contains("missing_status=410"))
        keyed.foreach: route =>
          val header = route.parameters.toList.flatten.find(_.name == "Idempotency-Key")
          assert(header.exists(h =>
            h.in == "header" && !h.required && h.schema.maxLength.contains(128)
          ))
          assert(Set("401", "409", "422").subsetOf(route.responses.keySet))

  test("reject unsupported targets, unscoped replay and unknown key values"):
    for
      ir     <- fixture
      source <- IO.blocking(Files.readString(Path.of("fixtures/runtime/keyed_loans.spec")))
      explicit <- SpecFixtures.buildFromSource(
                    "application-id",
                    source.replace("entity Loan {", "entity Loan { id: Int")
                  )
      invalid <- SpecFixtures.buildFromSource("bad", source.replace(" = true", " = 12"))
    yield
      List("go-chi-sqlite", "ts-express-postgres", "python-fastapi-mysql").foreach: target =>
        assert(IdempotencySupport.unsupported(Annotate.buildProfiledService(ir, target)).isDefined)
      val profiled = Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      val okDelete = profiled.copy(operations =
        profiled.operations.map(op =>
          if op.operationName == "DeleteLoan" then
            op.copy(endpoint = op.endpoint.copy(successStatus = 200))
          else op
        )
      )
      assertEquals(IdempotencySupport.unsupported(okDelete), None)
      val deletes = OpenApi.buildOpenApiDocument(okDelete).paths.values.flatMap(_.delete)
      assert(deletes.exists(_.responses.get("200").exists(_.content.isEmpty)))
      val overrides = List((PUT(), 201), (POST(), 409), (POST(), 204))
      overrides.foreach: (method, status) =>
        val invalidRequest = profiled.copy(operations =
          profiled.operations.filter(_.operationName == "CreateLoan").map(op =>
            op.copy(endpoint = op.endpoint.copy(method = method, successStatus = status))
          )
        )
        assert(IdempotencySupport.unsupported(invalidRequest).isDefined)
      val public = profiled.copy(operations = profiled.operations.map(_.copy(requiresAuth = Nil)))
      assert(IdempotencySupport.unsupported(public).exists(_.contains("JWT")))
      val incompatible = Annotate.buildProfiledService(explicit, "python-fastapi-postgres")
      assert(
        IdempotencySupport.unsupported(incompatible).exists(_.contains("database-generated id"))
      )
      assert(Validate.validateConventions(svcConventions(invalid), invalid).nonEmpty)

  test("unkeyed operations have no extra header, dependency or table"):
    SpecFixtures.loadProfiled("todo_list").map: service =>
      val files = Emit.emitProject(service)
      assert(!files.exists(_.path == "app/idempotency.py"))
      assert(!files.exists(_.content.contains("vowfox_idempotency")))
      assert(!files.exists(_.content.contains("Idempotency-Key")))
