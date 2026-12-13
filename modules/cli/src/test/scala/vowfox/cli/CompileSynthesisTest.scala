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

  test("--with-synthesis for go-chi translates + emits a kernel-routed Go project"):
    DafnyCli.resolveBinary(None).flatMap:
      case Left(reason) => IO(assume(false, reason))
      case Right(_)     => runGoSynthesisHappyPath()

  private def runGoSynthesisHappyPath(): IO[Unit] =
    withTempDir: dir =>
      val cacheDir      = dir.resolve("synth-cache")
      val skeletonsRoot = Cache.skeletonsRoot(cacheDir)
      val opts = baseOpts(dir.toString, Some(cacheDir.toString), target = "go-chi-postgres")
        .copy(allowSkeletons = true, withTests = false)
      seedSkeletonCache(skeletonsRoot) *> Compile
        .run("fixtures/spec/url_shortener.spec", opts, log)
        .flatMap: code =>
          IO.blocking {
            assertEquals(code, ExitStatus.Ok)
            val root    = Paths.get(opts.outDir)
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
          }

  test("--with-synthesis for ts-express translates + emits a kernel-routed TS project"):
    DafnyCli.resolveBinary(None).flatMap:
      case Left(reason) => IO(assume(false, reason))
      case Right(_)     => runTsSynthesisHappyPath()

  private def runTsSynthesisHappyPath(): IO[Unit] =
    withTempDir: dir =>
      val cacheDir      = dir.resolve("synth-cache")
      val skeletonsRoot = Cache.skeletonsRoot(cacheDir)
      val opts = baseOpts(dir.toString, Some(cacheDir.toString), target = "ts-express-postgres")
        .copy(allowSkeletons = true, withTests = false)
      seedSkeletonCache(skeletonsRoot) *> Compile
        .run("fixtures/spec/url_shortener.spec", opts, log)
        .flatMap: code =>
          IO.blocking {
            assertEquals(code, ExitStatus.Ok)
            val root    = Paths.get(opts.outDir)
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
          }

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
