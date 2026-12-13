package vowfox.codegen

import munit.CatsEffectSuite
import vowfox.codegen.testutil.SpecFixtures
import vowfox.profile.Annotate

class EmitTsTest extends CatsEffectSuite:

  test("emitProject for ts-express-postgres produces a valid TS project layout for url_shortener"):
    SpecFixtures.loadProfiled("url_shortener", "ts-express-postgres").map: profiled =>
      val files = Emit.emitProject(profiled).map(f => f.path -> f.content).toMap
      val expected = List(
        "package.json",
        "tsconfig.json",
        "prisma/schema.prisma",
        "src/index.ts",
        "src/app.ts",
        "src/config.ts",
        "src/prisma.ts",
        "src/pagination.ts",
        "src/middleware/error.ts",
        "src/middleware/validate.ts",
        "src/routes/index.ts",
        "src/routes/urlMappings.ts",
        "src/services/urlMapping.ts",
        "src/schemas/urlMapping.ts",
        "src/types/urlMapping.ts",
        "Dockerfile",
        "docker-compose.yml",
        ".env.example",
        "Makefile",
        ".gitignore",
        ".dockerignore",
        "README.md",
        ".github/workflows/ci.yml",
        "tests/health.test.ts",
        "openapi.yaml",
        ".spec-snapshot.json",
        "prisma/migrations/migration_lock.toml",
        "prisma/migrations/001_initial_schema/migration.sql",
        "prisma/migrations/001_initial_schema/down.sql"
      )
      expected.foreach: p =>
        assert(files.contains(p), s"missing file $p; emitted: ${files.keys.toList.sorted}")

      val initialMig = files("prisma/migrations/001_initial_schema/migration.sql")
      assert(initialMig.contains("CREATE TABLE url_mappings"), initialMig)
      assert(initialMig.contains("CONSTRAINT pk_url_mappings PRIMARY KEY"), initialMig)

      val lock = files("prisma/migrations/migration_lock.toml")
      assert(lock.contains("""provider = "postgresql""""), lock)

      val pkg = files("package.json")
      assert(pkg.contains("\"@generated/url-shortener\""), pkg)
      assert(pkg.contains("\"express\""), pkg)
      assert(pkg.contains("\"@prisma/client\""), pkg)
      assert(pkg.contains("\"zod\""), pkg)

      // migrate-down requires NAME and validates it against [A-Za-z0-9_-]+ before
      // interpolating into the raw `DELETE FROM _prisma_migrations` SQL — Prisma's
      // db execute --stdin has no parameter binding, so the regex gate is the
      // injection / mangled-SQL guard.
      val makefile = files("Makefile")
      assert(makefile.contains("Usage: make migrate-down NAME="), makefile)
      assert(makefile.contains("[A-Za-z0-9_-]+"), makefile)
      assert(makefile.contains("DELETE FROM _prisma_migrations"), makefile)

      val tsconfig = files("tsconfig.json")
      assert(tsconfig.contains("\"strict\": true"), tsconfig)
      assert(tsconfig.contains("\"target\": \"ES2022\""), tsconfig)

      val schema = files("prisma/schema.prisma")
      assert(schema.contains("model UrlMapping"), schema)
      assert(schema.contains("@@map(\"url_mappings\")"), schema)
      // Entity fields are snake in Prisma and match their column, so no field-level @map.
      assert(schema.contains("created_at DateTime"), schema)
      assert(!schema.contains("@map(\"created_at\")"), schema)

      val routes = files("src/routes/urlMappings.ts")
      assert(routes.contains("registerUrlMappingRoutes"), routes)
      assert(routes.contains("app.post(\n    '/shorten'"), routes)
      assert(routes.contains("app.get(\n    '/:code'"), routes)
      assert(routes.contains("app.delete(\n    '/:code'"), routes)
      assert(routes.contains("res.redirect(302, result.url)"), routes)

      val service = files("src/services/urlMapping.ts")
      // Resolve carries a spec side-effect (click_count++) the engine can't derive, so it is a
      // fail-loud stub — not a silent findFirst that drops the increment (matches fastapi).
      assert(service.contains("throw new Error('resolve not implemented')"), service)
      assert(service.contains("prisma.urlMapping.deleteMany"), service)
      assert(service.contains("prisma.urlMapping.findMany"), service)

      val schemas = files("src/schemas/urlMapping.ts")
      assert(schemas.contains("UrlMappingCreateSchema"), schemas)
      assert(schemas.contains("ShortenRequestSchema"), schemas)
      assert(schemas.contains("z.string()"), schemas)

      val types = files("src/types/urlMapping.ts")
      assert(types.contains("interface UrlMapping"), types)
      assert(types.contains("interface UrlMappingCreate"), types)
      assert(types.contains("interface UrlMappingRead"), types)
      assert(types.contains("interface ShortenRequest"), types)
      assert(types.contains("interface ErrorResponse"), types)

  test("kernel-routed ts services hydrate and persist under per-op scopes"):
    SpecFixtures.loadIR("url_shortener").map: ir =>
      val profiledBase = Annotate.buildProfiledService(ir, "ts-express-postgres")
      val profiled =
        Annotate.attachDafnyMethods(
          profiledBase,
          Map("Shorten" -> "Shorten", "Resolve" -> "Resolve")
        )
      val kernel = DafnyKernel(
        packagePath = DafnyKernel.JsDefaultPackagePath,
        files = Map("kernel.cjs" -> "// kernel\n"),
        bindings =
          List(OperationBinding("Shorten", "Shorten"), OperationBinding("Resolve", "Resolve"))
      )
      val files = Emit.emitProject(profiled, EmitOptions(dafnyKernel = Some(kernel)))
      val service = files
        .find(_.path == "src/services/urlMapping.ts")
        .map(_.content)
        .getOrElse(fail("no urlMapping service emitted"))
      assert(
        service.contains("const [state, hydrated] = await hydrateState(tx, scope);"),
        s"kernel ops must hydrate state with the op's scope and keep the loaded-keys record — got:\n$service"
      )
      assert(
        service.contains("await persistState(tx, state, hydrated);"),
        s"kernel ops must persist the mutated state under the hydrated record — got:\n$service"
      )
      // Resolve reads both relations at the path param's key; Shorten's
      // candidate-freshness check forces both whole.
      val resolveScope =
        """    const scope: HydrationScope = {
          |      metadata: [{ kind: 'keys', keys: [code] }],
          |      store: [{ kind: 'keys', keys: [code] }],
          |    };""".stripMargin
      assert(
        service.contains(resolveScope),
        s"resolve should hydrate both relations keyed by code — got:\n$service"
      )
      assert(
        service.contains(
          "const scope: HydrationScope = { metadata: [{ kind: 'full' }], store: [{ kind: 'full' }] };"
        ),
        s"shorten should hydrate both relations whole — got:\n$service"
      )
      val bridge = files
        .find(_.path == "src/services/stateBridge.ts")
        .map(_.content)
        .getOrElse(fail("no state bridge emitted"))
      assert(
        bridge.contains("): Promise<[unknown, HydratedRecord]> => {"),
        s"hydrate must return the state alongside the loaded-keys record — got:\n$bridge"
      )
      assert(
        bridge.contains("hydrated?: HydratedRecord,"),
        s"persist must consume the hydrated record, not the request scope — got:\n$bridge"
      )
      assert(
        bridge.contains("where: { code: { in: metadataInputKeys as string[] } },"),
        s"keyed scopes must confine the load to the named keys — got:\n$bridge"
      )
      assert(
        bridge.contains("? { code: { in: ([...metadataSel.keys] as string[]).sort() } }"),
        s"the persist delete scan must confine to the hydrated keys — got:\n$bridge"
      )
