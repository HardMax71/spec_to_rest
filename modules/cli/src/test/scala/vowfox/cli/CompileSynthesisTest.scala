package vowfox.cli

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.dafny.Generator as DafnyGenerator
import vowfox.ir.generated.VowfoxGenerated.LlmSynthesis
import vowfox.ir.generated.VowfoxGenerated.classificationOperationName
import vowfox.ir.generated.VowfoxGenerated.classificationStrategy
import vowfox.parser.Builder
import vowfox.parser.Parse
import vowfox.synth.Cache
import vowfox.synth.CacheEntry
import vowfox.synth.CacheOutcome
import vowfox.synth.DafnyCli
import vowfox.synth.FileAssembly
import vowfox.synth.SkeletonGenerator
import vowfox.synth.TokenUsage

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import scala.jdk.CollectionConverters.*

class CompileSynthesisTest extends CatsEffectSuite:
  private val urlShortener = "fixtures/spec/url_shortener.spec"

  private def log: Logger =
    Logger.fromFlags(verbose = false, quiet = true)

  private def withTempDir(body: Path => IO[Unit]): IO[Unit] =
    IO.blocking(Files.createTempDirectory("vowfox-compile-synth-")).flatMap: dir =>
      body(dir).guarantee(IO.blocking(deleteRecursively(dir)).attempt.void)

  private def deleteRecursively(dir: Path): Unit =
    if Files.exists(dir) then
      val stream = Files.walk(dir)
      try
        val it = stream.sorted(java.util.Comparator.reverseOrder()).iterator()
        while it.hasNext do
          val _ = Files.deleteIfExists(it.next())
      finally stream.close()

  private def baseOpts(
      outDir: String,
      cacheDir: Option[String],
      target: String = "python-fastapi-postgres"
  ): CompileOptions =
    CompileOptions(
      target = target,
      outDir = outDir,
      ignoreVerify = true,
      withSynthesis = true,
      synthesisCacheDir = cacheDir
    )

  test("--with-synthesis without verified cache exits Violations and points at synth verify"):
    withTempDir: dir =>
      val opts = baseOpts(dir.toString, Some(dir.resolve("synth-cache").toString))
      Compile
        .run("fixtures/spec/url_shortener.spec", opts, log)
        .map(code => assertEquals(code, ExitStatus.Violations))

  test("--with-synthesis on a 0-LLM_SYNTHESIS spec emits no kernel/adapter files (#27 review)"):
    withTempDir: dir =>
      val opts = baseOpts(dir.toString, Some(dir.resolve("synth-cache").toString))
      for
        code <- Compile.run("fixtures/lint/passing.spec", opts, log)
        files <- IO.blocking:
                   val stream = Files.walk(dir)
                   try stream.iterator.asScala.map(dir.relativize).map(_.toString).toSet
                   finally stream.close()
      yield
        assertEquals(code, ExitStatus.Ok)
        assert(
          files.forall(p => !p.startsWith("app/dafny_kernel")),
          s"kernel files leaked into 0-LLM_SYNTHESIS output: ${files.filter(_.startsWith("app/dafny_kernel"))}"
        )
        assert(
          !files.contains("app/services/_dafny_adapter.py"),
          "adapter file leaked into 0-LLM_SYNTHESIS output"
        )
        assert(
          !files.contains("app/services/_synth.py"),
          "synth marker file leaked into 0-LLM_SYNTHESIS output"
        )

  test("loadVerifiedBodies reports the missing operation by name"):
    withTempDir: dir =>
      val cacheDir     = dir.resolve("synth-cache")
      val verifiedRoot = cacheDir.resolve("verified")
      val opts         = baseOpts(dir.toString, Some(cacheDir.toString))
      val seed: IO[Unit] =
        for
          _       <- IO.blocking(Files.createDirectories(verifiedRoot))
          source  <- IO.blocking(Files.readString(Paths.get("fixtures/spec/url_shortener.spec")))
          parsedE <- Parse.parseSpec(source)
          parsed   = parsedE.toOption.getOrElse(fail("parse failed"))
          builtE  <- Builder.buildIR(parsed.tree)
          built    = builtE.toOption.getOrElse(fail("build failed"))
          dafny    = DafnyGenerator.generate(built).getOrElse(fail("dafny gen failed"))
          header   = dafny.methods.find(_.name == "Shorten").getOrElse(fail("Shorten missing"))
          cache   <- Cache.make(verifiedRoot)
          key      = Cache.keyFor(header, "claude-sonnet-4-6", 1.0)
          entry = CacheEntry(
                    candidate = "stub",
                    body = "assume false;",
                    usage = TokenUsage(0, 0),
                    model = "claude-sonnet-4-6",
                    promptVersion = vowfox.synth.SynthPromptVersion
                  )
          _ <- cache.store(key, entry)
        yield ()

      seed *> Compile
        .run("fixtures/spec/url_shortener.spec", opts, log)
        .map(code => assertEquals(code, ExitStatus.Violations))

  test("--allow-skeletons + skeletons cache populated → compile succeeds with warning"):
    DafnyCli.resolveBinary(None).flatMap:
      case Left(reason) => IO(assume(false, reason))
      case Right(_)     => runAllowSkeletonsHappyPath()

  private def seedSkeletonCache(skeletonsRoot: Path): IO[Unit] =
    for
      _       <- IO.blocking(Files.createDirectories(skeletonsRoot))
      source  <- IO.blocking(Files.readString(Paths.get("fixtures/spec/url_shortener.spec")))
      parsedE <- Parse.parseSpec(source)
      parsed   = parsedE.toOption.getOrElse(fail("parse failed"))
      builtE  <- Builder.buildIR(parsed.tree)
      built    = builtE.toOption.getOrElse(fail("build failed"))
      dafny    = DafnyGenerator.generate(built).getOrElse(fail("dafny gen failed"))
      cache   <- Cache.make(skeletonsRoot)
      synthOps = vowfox.convention.Classify
                   .classifyOperations(built)
                   .filter(c =>
                     classificationStrategy(c) match {
                       case _: LlmSynthesis => true
                       case _               => false
                     }
                   )
      _ <- synthOps.foldLeft(IO.unit): (acc, c) =>
             acc *> IO {
               dafny.methods
                 .find(_.name == classificationOperationName(c))
                 .map: header =>
                   val body = SkeletonGenerator.fallbackBody(
                     header,
                     attempts = 1,
                     finalStrategy = "ZeroShot",
                     finalModel = "claude-sonnet-4-6",
                     reason = "test"
                   )
                   val key = Cache.keyFor(header, "claude-sonnet-4-6", 1.0)
                   // Mirror FallbackOrchestrator.persistSkeleton: the candidate is the
                   // WHOLE spliced file, so helper extraction on skeleton entries would
                   // duplicate the module prefix if it were not gated off.
                   val full = FileAssembly
                     .splice(dafny.text, header.name, body)
                     .toOption
                     .getOrElse(dafny.text)
                   val entry = CacheEntry(
                     candidate = full,
                     body = body,
                     usage = TokenUsage(0, 0),
                     model = "claude-sonnet-4-6",
                     promptVersion = vowfox.synth.SynthPromptVersion,
                     outcome = CacheOutcome.Skeleton
                   )
                   (key, entry)
             }.flatMap:
               case Some((k, e)) => cache.store(k, e)
               case None         => IO.unit
    yield ()

  private def runAllowSkeletonsHappyPath(): IO[Unit] =
    withTempDir: dir =>
      val cacheDir      = dir.resolve("synth-cache")
      val skeletonsRoot = Cache.skeletonsRoot(cacheDir)
      val opts =
        baseOpts(dir.toString, Some(cacheDir.toString)).copy(allowSkeletons = true)
      seedSkeletonCache(skeletonsRoot) *> Compile
        .run("fixtures/spec/url_shortener.spec", opts, log)
        .map: code =>
          assertEquals(code, ExitStatus.Ok)
          val kernelDir = Paths.get(opts.outDir).resolve("app/dafny_kernel")
          assert(
            Files.isDirectory(kernelDir),
            s"kernel emitted under $kernelDir even when only skeletons cached"
          )

  private def checkSynthesis(target: String)(check: Path => Unit): IO[Unit] =
    DafnyCli.resolveBinary(None).flatMap:
      case Left(reason) => IO(assume(false, reason))
      case Right(_) =>
        withTempDir: dir =>
          val cacheDir = dir.resolve("synth-cache")
          val opts = baseOpts(dir.toString, Some(cacheDir.toString), target = target)
            .copy(allowSkeletons = true, withTests = false)
          for
            _    <- seedSkeletonCache(Cache.skeletonsRoot(cacheDir))
            code <- Compile.run("fixtures/spec/url_shortener.spec", opts, log)
            _ <- IO.blocking {
                   assertEquals(code, ExitStatus.Ok)
                   check(Paths.get(opts.outDir))
                 }
          yield ()

  test("--with-synthesis for go-chi translates + emits a kernel-routed Go project"):
    checkSynthesis("go-chi-postgres"): root =>
      val kernel  = root.resolve("internal/dafnykernel/kernel.go")
      val adapter = root.resolve("internal/dafnykernel/adapter.go")
      val service = root.resolve("internal/services/url_mapping.go")
      assert(Files.isRegularFile(kernel), s"kernel src/ not stripped to $kernel")
      assert(Files.isRegularFile(adapter), s"adapter not emitted at $adapter")
      assert(
        !Files.exists(root.resolve("internal/dafnykernel/src")),
        "src/ prefix leaked into the emitted kernel layout"
      )
      val svc = Files.readString(service)
      assert(
        svc.contains("dafnykernel.Companion_Default___.Shorten(state,"),
        s"service should route Shorten through the kernel — got:\n$svc"
      )
      assert(
        Files.readString(kernel).contains("internal/dafnykernel/dafny"),
        "kernel runtime import should be module-qualified"
      )

  test("--with-synthesis for ts-express translates + emits a kernel-routed TS project"):
    checkSynthesis("ts-express-postgres"): root =>
      val kernel  = root.resolve("src/dafnyKernel/kernel.cjs")
      val adapter = root.resolve("src/dafnyKernel/adapter.ts")
      val service = root.resolve("src/services/urlMapping.ts")
      assert(Files.isRegularFile(kernel), s"kernel.js not renamed to .cjs at $kernel")
      assert(Files.isRegularFile(adapter), s"adapter not emitted at $adapter")
      assert(
        !Files.exists(root.resolve("src/dafnyKernel/kernel.js")),
        "kernel.js should have been renamed to kernel.cjs"
      )
      assert(
        Files.readString(kernel).contains("module.exports = { _module, _dafny };"),
        "kernel.cjs should re-export the module + runtime"
      )
      assert(
        Files.readString(service).contains("companion.Shorten(state, ") &&
          Files.readString(service).contains("stringToDafny(candCode)"),
        s"service should route Shorten through the kernel — got:\n${Files.readString(service)}"
      )

  test("compile rechecks an accepted body against the current invariant before writing"):
    DafnyCli.resolveBinary(None).flatMap:
      case Left(reason) => IO(assume(false, reason))
      case Right(binary) =>
        withTempDir: dir =>
          val spec    = Paths.get("docs/public/examples/library-loans.spec")
          val body    = dir.resolve("borrow-body.dfy")
          val changed = dir.resolve("changed.spec")
          val cache   = Some(dir.resolve("cache").toString)
          val good = baseOpts(dir.resolve("valid").toString, cache).copy(
            synthesisPartial = true,
            dafnyBin = Some(binary)
          )
          val bad = good.copy(outDir = dir.resolve("invalid").toString)
          for
            _ <- IO.blocking:
                   Files.writeString(
                     body,
                     "loan := Loan(copy, reader);\nst.loans := st.loans[copy := loan];"
                   )
                   val source = Files.readString(spec)
                   Files.writeString(
                     changed,
                     source.replace("c in copies and", "c != 7 and c in copies and")
                   )
            accept = SynthAcceptOptions(
                       "Borrow",
                       body.toString,
                       good.synthesisModel,
                       good.synthesisTemperature,
                       cache,
                       Some(binary),
                       60
                     )
            _ <- Synth.runAccept(spec.toString, accept, log).assertEquals(ExitStatus.Ok)
            _ <- Compile.run(spec.toString, good, log).assertEquals(ExitStatus.Ok)
            _ <- Compile.run(changed.toString, bad, log).assertEquals(ExitStatus.Violations)
            _ <- IO.blocking(Files.exists(Paths.get(bad.outDir))).assertEquals(false)
          yield ()

  test("--allow-skeletons but no skeletons either → still fails with helpful error"):
    withTempDir: dir =>
      val opts =
        baseOpts(dir.toString, Some(dir.resolve("synth-cache").toString)).copy(allowSkeletons =
          true
        )
      Compile
        .run("fixtures/spec/url_shortener.spec", opts, log)
        .map(code => assertEquals(code, ExitStatus.Violations))

  test("the actual route wins over the strategy and placeholders do not count as complete"):
    Check.withValidatedIR(urlShortener, log): (ir, _, _) =>
      val service  = vowfox.profile.Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      val disabled = Implementation.report(service, Set.empty, Set.empty, Map.empty).toMap
      assertEquals(disabled("ListAll"), Implementation.Direct)
      assertEquals(disabled("Delete"), Implementation.Direct)
      assertEquals(disabled("Shorten").label, "stub")
      assertEquals(disabled("Resolve").label, "stub")
      val routed =
        Implementation.report(service, Set("Shorten", "Resolve"), Set("Resolve"), Map.empty).toMap
      assertEquals(routed("Shorten"), Implementation.Verified)
      assertEquals(routed("Resolve"), Implementation.Skeleton)
      assertEquals(routed("Resolve").complete, false)
      IO.pure(ExitStatus.Ok)
    .assertEquals(ExitStatus.Ok)

  test("an empty cache permits explicit partial compilation but strict mode writes nothing"):
    withTempDir: dir =>
      val output = dir.resolve("project")
      val cache  = dir.resolve("empty")
      val opts   = baseOpts(output.toString, Some(cache.toString)).copy(synthesisPartial = true)
      for
        _ <- Compile.run(urlShortener, opts.copy(requireImplemented = true), log).assertEquals(
               ExitStatus.Violations
             )
        _ <- IO.blocking(assert(!Files.exists(output)))
        _ <- Compile.run(urlShortener, opts, log).assertEquals(ExitStatus.Ok)
        _ <- IO.blocking:
               assert(Files.readString(output.resolve("app/services/url_mapping.py")).contains(
                 "NotImplementedError"
               ))
               assert(!Files.exists(output.resolve("app/dafny_kernel")))
               assert(!Files.exists(cache))
      yield ()

  test("strict offline builds implement reversed scalar comparisons and integer negation"):
    withTempDir: dir =>
      val spec = dir.resolve("balance.spec")
      val source = """service Balance {
        |  state { balance: Int }
        |  operation Reverse {
        |    requires: 0 < balance
        |    ensures: balance' = -(pre(balance) + 1)
        |  }
        |}""".stripMargin
      val opts = CompileOptions(
        "python-fastapi-sqlite",
        dir.toString,
        ignoreVerify = true,
        requireImplemented = true
      )
      for
        _ <- IO.blocking(Files.writeString(spec, source))
        _ <- Compile.run(spec.toString, opts, log).assertEquals(ExitStatus.Ok)
        _ <- IO.blocking:
               val service = Files.readString(dir.resolve("app/services/state_ops.py"))
               assert(service.contains("ServiceState.balance > 0"), service)
               assert(service.contains("(0 - (ServiceState.balance + 1))"), service)
      yield ()

  test("an untranslatable operation is reported as a stub even with no cache to read"):
    withTempDir: dir =>
      val spec = dir.resolve("subset.spec")
      val source = """service Library {
        | entity Book { id: Int title: String }
        | state { books: Set[Book] }
        | operation Sample {
        |   input: limit_size: Int
        |   output: selected: Set[Book]
        |   requires: limit_size >= 0
        |   ensures: selected in ^books and #selected <= limit_size
        | }
        | conventions { Sample.http_method = "POST" Sample.http_path = "/sample" }
        |}""".stripMargin
      val opts = baseOpts(dir.resolve("out").toString, Some(dir.resolve("empty").toString))
      for
        _      <- IO.blocking(Files.writeString(spec, source))
        parsed <- Parse.parseSpec(source)
        ir     <- Builder.buildIR(parsed.toOption.getOrElse(fail("parse")).tree)
        output = DafnyGenerator.generate(ir.toOption.getOrElse(fail("IR"))).toOption.getOrElse(fail(
                   "Dafny"
                 ))
        _ = assert(
              output.skipped.exists((name, why) => name == "Sample" && why.contains("powerset")),
              output.skipped.toString
            )
        _ <- Compile.run(spec.toString, opts.copy(requireImplemented = true), log).assertEquals(
               ExitStatus.Violations
             )
        _ <- Compile.run(spec.toString, opts, log).assertEquals(ExitStatus.Ok)
      yield ()

  test("one budget covers only uncached operations and the compiler reloads the verified result"):
    val part     = FileAssembly.MethodPart("local fixture", outcome = CacheOutcome.Verified)
    val existing = Map("Shorten" -> part, "Resolve" -> part.copy(outcome = CacheOutcome.Skeleton))
    val limits   = GenerationLimits(256, 2, 0.12, 1024L)
    for
      source <- IO.blocking(Files.readString(Paths.get(urlShortener)))
      parsed <- Parse.parseSpec(source)
      built  <- Builder.buildIR(parsed.toOption.getOrElse(fail("parse")).tree)
      ir      = built.toOption.getOrElse(fail("IR"))
      service = vowfox.profile.Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      direct  = Implementation.direct(service)
      needed = vowfox.convention.Classify.classifyOperations(ir).filterNot(c =>
                 direct(classificationOperationName(c))
               )
      cache <- cats.effect.Ref.of[IO, Map[String, FileAssembly.MethodPart]](existing.updated(
                 "ListAll",
                 part
               ))
      offline <-
        Compile.prepareBodies(needed, None, cache.get)((_, _) => fail("offline provider call"))
      _ = assertEquals(offline.toOption, Some(existing))
      populated <- Compile.prepareBodies(needed, Some(limits), cache.get): (ops, budget) =>
                     assertEquals(ops.map(classificationOperationName), List("Resolve"))
                     assertEquals(budget, limits)
                     cache.update(_.updated("Resolve", part)).as(ExitStatus.Ok)
      again <- Compile.prepareBodies(needed, Some(limits), cache.get)((_, _) =>
                 fail("repeated provider call")
               )
    yield
      assertEquals(populated.toOption.flatMap(_.get("Resolve")), Some(part))
      assertEquals(again.toOption, populated.toOption)
      assertEquals(again.toOption.flatMap(_.get("ListAll")), None)
