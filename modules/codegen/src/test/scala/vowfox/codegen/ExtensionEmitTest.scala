package vowfox.codegen

import munit.CatsEffectSuite
import vowfox.codegen.testutil.SpecFixtures

class ExtensionEmitTest extends CatsEffectSuite:

  private val cases = List(
    ("python-fastapi-postgres", "app/extensions/__init__.py"),
    ("go-chi-postgres", "internal/extensions/extensions.go"),
    ("ts-express-postgres", "src/extensions/index.ts")
  )

  cases.foreach: (target, extPath) =>
    test(s"$target emits the extension scaffold with preserve=true"):
      SpecFixtures.loadProfiled("url_shortener", target).map: profiled =>
        val files = Emit.emitProject(profiled)
        val ext = files.find(_.path == extPath).getOrElse(
          fail(s"$target did not emit $extPath; got: ${files.map(_.path).mkString(", ")}")
        )
        assert(ext.preserve, s"$extPath must be marked preserve=true")
        assert(ext.content.nonEmpty, s"$extPath stub should be non-empty")

  private def emittedContent(target: String, path: String): cats.effect.IO[String] =
    SpecFixtures.loadProfiled("url_shortener", target).map: profiled =>
      Emit
        .emitProject(profiled)
        .find(_.path == path)
        .map(_.content)
        .getOrElse(fail(s"$target did not emit $path"))

  List(
    (
      "python main.py imports register_extensions and calls it before include_router",
      "python-fastapi-postgres",
      "app/main.py",
      "from app.extensions import register as register_extensions",
      "register_extensions(app)",
      "app.include_router("
    ),
    (
      "go main.go calls extensions.Register before any spec-derived route registration",
      "go-chi-postgres",
      "cmd/server/main.go",
      "/internal/extensions\"",
      "extensions.Register(r, db)",
      "r.Get(\"/health\""
    ),
    (
      "ts app.ts calls registerExtensions before mountRoutes",
      "ts-express-postgres",
      "src/app.ts",
      "from './extensions/index.js'",
      "registerExtensions(app)",
      "mountRoutes(app)"
    )
  ).foreach: (name, target, path, extensionImport, register, route) =>
    test(name):
      emittedContent(target, path).map: main =>
        assert(main.contains(extensionImport), s"$path must import $extensionImport\n$main")
        val registered = main.indexOf(register)
        val mounted    = main.indexOf(route)
        assert(registered >= 0, s"$path must call $register\n$main")
        assert(mounted >= 0, s"$path must call $route\n$main")
        assert(registered < mounted, s"$register must run before $route in $path\n$main")
