package vowfox.codegen

import munit.CatsEffectSuite
import vowfox.codegen.openapi.OpenApi
import vowfox.codegen.testutil.SpecFixtures
import vowfox.convention.Validate
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.Annotate

class AsyncJobTest extends CatsEffectSuite:
  List("sqlite", "postgres").foreach: db =>
    test(s"$db creates an authenticated job and polling contract"):
      SpecFixtures.loadIR("async_loans", "runtime").map: ir =>
        val profile = Annotate.buildProfiledService(ir, s"python-fastapi-$db")
        assertEquals(Validate.validateConventions(svcConventions(ir), ir), Nil)
        assertEquals(IdempotencySupport.unsupported(profile), None)
        val emitted = Emit.emitProject(profile).map(f => f.path -> f.content).toMap
        assert(emitted.contains("app/jobs.py"))
        assert(emitted("app/main.py").contains("async with worker():"))
        val admin   = emitted("app/routers/admin.py")
        val dequeue = admin.indexOf("DELETE FROM vowfox_jobs")
        assert(dequeue >= 0 && dequeue < admin.indexOf("delete(Loan)"))
        assert(emitted("alembic/versions/001_initial_schema.py").contains("idx_vowfox_jobs_scope"))
        assert(!emitted("app/services/loan.py").contains("self._session.commit()"))
        val paths  = OpenApi.buildOpenApiDocument(profile).paths
        val submit = paths("/loans").post
        val poll   = paths("/jobs/create_loan/{job_id}").get
        assert(submit.exists(r => r.responses("202").headers.exists(_.contains("Location"))))
        assert(submit.exists(r =>
          r.parameters.exists(_.exists(p => p.required && p.name == "Idempotency-Key"))
        ))
        assert(submit.flatMap(_.security).nonEmpty)
        assertEquals(poll.flatMap(_.security), submit.flatMap(_.security))
        assert(poll.exists(r => Set("200", "401", "404").subsetOf(r.responses.keySet)))

  test("unsupported targets, ambiguous job ownership and duplicate key mechanisms fail closed"):
    SpecFixtures.loadIR("async_loans", "runtime").map: ir =>
      List("go-chi-sqlite", "ts-express-postgres", "python-fastapi-mysql").foreach: target =>
        assert(IdempotencySupport.unsupported(Annotate.buildProfiledService(ir, target)).isDefined)
      val profile = Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      val public  = profile.operations.map(_.copy(requiresAuth = Nil))
      assert(
        IdempotencySupport.unsupported(profile.copy(operations = public)).exists(_.contains("JWT"))
      )
      val keyed = profile.operations.map(_.copy(idempotencyKey = true))
      assert(
        IdempotencySupport.unsupported(profile.copy(operations = keyed)).exists(_.contains("async"))
      )

  test("synchronous APIs start no workers and create no queue"):
    SpecFixtures.loadProfiled("todo_list").map: profile =>
      val project = Emit.emitProject(profile)
      assert(!project.exists(_.path == "app/jobs.py"))
      assert(!project.exists(_.content.contains("vowfox_jobs")))
