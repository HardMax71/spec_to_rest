package vowfox.codegen

import munit.CatsEffectSuite
import vowfox.codegen.testutil.SpecFixtures
import vowfox.profile.Annotate

class OperationClockTest extends CatsEffectSuite:

  List(
    (
      "go-chi",
      DafnyKernel.GoDefaultPackagePath,
      "kernel.go",
      "m_vowfox_externs_now()",
      "defer dafnykernel.BeginOperationClock()()"
    ),
    (
      "ts-express",
      DafnyKernel.JsDefaultPackagePath,
      "kernel.js",
      "vowfox_externs_now()",
      "withOperationTime(async () => {"
    ),
    (
      "python-fastapi",
      DafnyKernel.PythonDefaultPackagePath,
      "module_.py",
      "vowfox_externs_now()",
      "@with_operation_time"
    )
  ).foreach: (target, path, file, call, scope) =>
    test(s"$target samples once before the kernel guard and candidate retries"):
      SpecFixtures.loadIR("url_shortener").map: ir =>
        val base     = Annotate.buildProfiledService(ir, s"$target-postgres")
        val profiled = Annotate.attachDafnyMethods(base, Map("Shorten" -> "Shorten"))
        val kernel =
          DafnyKernel(path, Map(file -> call), List(OperationBinding("Shorten", "Shorten")))
        val files = Emit.emitProject(profiled, EmitOptions(dafnyKernel = Some(kernel)))
        val service =
          files.find(_.content.contains("RequiresShorten(")).getOrElse(fail("no service"))
        val start = service.content.indexOf(scope)
        assert(start >= 0 && start < service.content.indexOf("RequiresShorten("), service.content)
        assertEquals(service.content.indexOf(scope, start + 1), -1)
        assert(!kernel.copy(files = Map("_externs.py" -> DafnyKernel.PythonExternShim)).usesClock)
