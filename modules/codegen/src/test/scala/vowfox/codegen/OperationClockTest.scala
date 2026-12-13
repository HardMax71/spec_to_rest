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
    test(s"$target scopes the Shorten guard and body to one sample"):
      SpecFixtures.loadIR("url_shortener").map: ir =>
        val base     = Annotate.buildProfiledService(ir, s"$target-postgres")
        val profiled = Annotate.attachDafnyMethods(base, Map("Shorten" -> "Shorten"))
        val kernel =
          DafnyKernel(path, Map(file -> call), List(OperationBinding("Shorten", "Shorten")))
        val files = Emit.emitProject(profiled, EmitOptions(dafnyKernel = Some(kernel)))
        val service =
          files.find(_.content.contains("RequiresShorten(")).getOrElse(fail("no service"))
        val lines  = service.content.linesIterator.toList
        val guard  = lines.indexWhere(_.contains("RequiresShorten("))
        val marker = lines.indexWhere(_.contains(scope))
        assert(marker >= 0 && marker < guard, service.content)
        val method = target match
          case "go-chi" =>
            assertEquals(lines(marker).trim, scope)
            assert(
              lines(marker - 1).startsWith("func (s *") && lines(marker - 1).contains(" Shorten(")
            )
            lines.slice(marker + 1, guard).forall(!_.startsWith("func "))
          case "python-fastapi" =>
            assertEquals(lines(marker).trim, scope)
            assert(lines(marker + 1).trim.startsWith("async def shorten("))
            lines.slice(marker + 2, guard).forall(!_.trim.startsWith("async def "))
          case _ =>
            assert(lines(marker).startsWith("export const shorten = async "))
            assert(lines(marker).endsWith(scope))
            lines.slice(marker + 1, guard).forall(!_.startsWith("export const "))
        assert(method, service.content)
        assertEquals(lines.count(_.contains(scope)), 1)
        assert(!kernel.copy(files = Map("_externs.py" -> DafnyKernel.PythonExternShim)).usesClock)
