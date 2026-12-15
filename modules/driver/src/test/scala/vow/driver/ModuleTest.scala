package vow.driver

import cats.effect.IO
import cats.syntax.all.*
import munit.CatsEffectSuite

import java.nio.file.Files
import java.nio.file.Path

class ModuleTest extends CatsEffectSuite:
  private val types = "edition 1 module Shared.Types version 1\nkey Id\ntype Count = Int[1..7]"
  private val inputs = """edition 1 module Shared.Events version 1
    |import Shared.Types version 1 { Count }
    |source Feed = Open(import: Count)""".stripMargin
  private val process = """edition 1 module Test.App version 1
    |import Shared.Events version 1 { Feed as Input }
    |key Job
    |process Job by Job {
    |  state Ready
    |  start Input.Open(import) -> Ready
    |  otherwise reject Duplicate
    |}""".stripMargin

  private def setup(
      folder: Path,
      code: String,
      library: String = inputs,
      base: String = types
  ): IO[String] =
    IO.blocking:
      val shared = Files.createDirectory(folder.resolve("Shared"))
      val _      = Files.writeString(shared.resolve("Types.v1.vow"), base)
      val _      = Files.writeString(shared.resolve("Events.v1.vow"), library)
      Files.writeString(folder.resolve("entry.vow"), code).toString

  private def command(status: Int, args: String*): IO[String] =
    Main.execute(args.toList).map: response =>
      assertEquals(response.status, status, response.ascii)
      response.ascii

  test("a standalone library must match its declared module and version before resolving imports"):
    Samples.scratch.use: folder =>
      for
        misplaced <- setup(folder, inputs)
        rejected  <- command(1, "check", misplaced)
        accepted  <- command(0, "inspect", folder.resolve("Shared/Events.v1.vow").toString)
      yield
        assert(rejected.contains("V121") && rejected.contains("Shared/Events.v1.vow"), rejected)
        assert(accepted.contains("LIBRARY Shared.Events version 1"), accepted)

  List(
    ("missing library", process.replace("Shared.Events", "Shared.Missing"), "V121"),
    ("zero version", process.replace("Events version 1", "Events version 0"), "V003"),
    ("no implicit exports", process.replace("Feed as", "Count as"), "V123"),
    ("duplicate name", process.replace("key Job", "key Input"), "V101"),
    ("duplicate selection", process.replace("Feed as", "Feed, Feed as"), "V101"),
    ("root cycle", process.replace("Shared.Events", "Test.App"), "V124"),
    (
      "conflicting versions",
      process.replace("key Job", "import Shared.Types version 2 { Id } key Job"),
      "V122"
    ),
    ("hidden type", process.replace("state Ready", "state Ready(value: Count)"), "V104"),
    (
      "imported aliases collide",
      process.replace("key Job", "import Shared.Types version 1 { Id as Input } key Job"),
      "V101"
    )
  ).foreach: (name, code, error) =>
    test(name):
      Samples.scratch.use: folder =>
        for
          file   <- setup(folder, code)
          result <- command(1, "lock", file)
          _      <- IO(assert(result.contains(error) && result.contains("entry.vow:"), result))
          _      <- IO.blocking(assert(!Files.exists(Path.of(file + ".lock"))))
        yield ()

  List(
    ("module name", types.replace("Types", "Bad"), "V125"),
    ("module version", types.replace("version 1", "version 2"), "V122"),
    ("module edition", types.replace("edition 1", "edition 2"), "V002"),
    (
      "transitive cycle",
      types.replace("key Id", "import Shared.Events version 1 { Feed } key Id"),
      "Test.App -> Shared.Events -> Shared.Types -> Shared.Events"
    ),
    ("unused declaration", types + "\ntype Bad = Int[9..1]", "V103"),
    ("unknown field type", types + "\nsink Log = Write(item: Unknown)", "V104"),
    ("ambiguous export", types + "\nsource Id = Start", "V101"),
    ("process in library", types + "\nprocess Job by Id {}", "V001")
  ).foreach: (name, base, error) =>
    test(s"library diagnostics report the right file for $name"):
      Samples.scratch.use: folder =>
        for
          file   <- setup(folder, process, base = base)
          result <- command(1, "inspect", file)
        yield assert(result.contains(error) && result.contains("Types.v1.vow:"), result)

  test("a shared range with a different owner is a different type"):
    Samples.scratch.use: folder =>
      val code = process.replace("key Job", "import Other version 1 { Count } key Job")
        .replace("state Ready", "state Ready(import: Count)").replace(
          "-> Ready",
          "-> Ready(import)"
        )
      for
        file <- setup(folder, code)
        _ <- IO.blocking(Files.writeString(
               folder.resolve("Other.v1.vow"),
               types.replace("Shared.Types", "Other")
             ))
        error <- command(1, "inspect", file)
      yield assert(
        error.contains("ERROR V110  Expected Other.Count, found Shared.Types.Count"),
        error
      )

  test("a symlink cannot import a library outside the process directory"):
    Samples.scratch.use: folder =>
      for
        root <- IO.blocking(Files.createDirectory(folder.resolve("nested")))
        file <- setup(root, process)
        _ <- IO.blocking:
               val lib = root.resolve("Shared/Types.v1.vow")
               Files.createSymbolicLink(lib, Files.move(lib, folder.resolve("external")))
        error <- command(1, "inspect", file)
      yield assert(error.contains("V121") && error.contains("Events.v1.vow:"), error)

  test("diagnostics identify the local import for unhandled variants"):
    Samples.scratch.use: folder =>
      for
        file  <- setup(folder, process, inputs + " | Finish")
        _     <- command(0, "lock", file)
        error <- command(1, "check", file)
      yield assert(
        error.contains("entry.vow:2:") && error.contains("V201") && error.contains("Input.Finish"),
        error
      )

  test("transitive pins protect every output and bind the decision to reviewed library contents"):
    Samples.scratch.use: folder =>
      val lib      = folder.resolve("Shared/Types.v1.vow")
      val out      = folder.resolve("out")
      val decision = out.resolve("JobDecision.scala")
      for
        file    <- setup(folder, process)
        pending <- command(0, "inspect", file)
        _       <- IO(assert(pending.contains("UNLOCKED"), pending))
        missing <- command(1, "build", file, "--out", out.toString)
        _       <- IO.blocking(assert(missing.contains("V126") && !Files.exists(out), missing))
        _       <- command(0, "lock", file)
        saved   <- Samples.read(file + ".lock")
        _ <- IO(assertEquals(
               saved.linesIterator.map(_.takeWhile(_ != ' ')).toList,
               List("vow-lock", "Shared.Events", "Shared.Types")
             ))
        before   <- command(0, "inspect", file)
        _        <- command(0, "build", file, "--out", out.toString)
        original <- Samples.read(decision.toString)
        _        <- IO(assert(original.contains("Imported_Shared_Types_Count"), original))
        _        <- IO.blocking(Files.writeString(lib, types + "\n// amended"))
        current  <- command(0, "inspect", file)
        _ <- IO(assert(
               current.startsWith("UNLOCKED") && current.contains("Review: Shared.Types."),
               current
             ))
        _ <- List(
               List("check", file),
               List("run", file),
               List("build", file, "--experimental", "--out", out.toString),
               List("emit-tests", file, "--out", out.toString),
               List("diff", file, file)
             ).traverse_ : args =>
               command(1, args*).map(error => assert(error.contains("V126"), error))
        _       <- Samples.read(decision.toString).assertEquals(original)
        _       <- IO.blocking(Files.writeString(lib, types + "\nkey Id"))
        _       <- command(1, "lock", file)
        _       <- Samples.read(file + ".lock").assertEquals(saved)
        _       <- IO.blocking(Files.writeString(lib, types + "\n// amended"))
        _       <- command(0, "lock", file)
        after   <- command(0, "inspect", file)
        _       <- command(0, "build", file, "--out", out.toString)
        updated <- Samples.read(decision.toString)
      yield
        assertNotEquals(before.linesIterator.drop(1).next(), after.linesIterator.drop(1).next())
        assertNotEquals(updated, original)

  test(
    "a name change across versions requires an explicit upgrade and retains the underlying type"
  ):
    Samples.scratch.use: folder =>
      val old = process.replace("key Job", "import Shared.Types version 1 { Count } key Job")
        .replace("state Ready", "state Ready(import: Count)").replace(
          "-> Ready",
          "-> Ready(import)"
        )
      val next = old.replace("Test.App version 1", "Test.App version 2")
        .replace("{ Count }", "{ Count as Units }").replace(": Count", ": Units")
      val out = folder.resolve("generated")
      for
        file   <- setup(folder, old)
        update <- IO.blocking(Files.writeString(folder.resolve("new.vow"), next).toString)
        spec <- IO.blocking(Files.writeString(
                  folder.resolve("rename.vow"),
                  "edition 1 module Test.App version 1 -> 2 process Job {}"
                ).toString)
        _      <- command(0, "lock", file)
        error  <- command(1, "emit-migration", file, update, spec, "--out", out.toString)
        _      <- IO(assert(error.contains("V126"), error))
        _      <- command(0, "lock", update)
        diff   <- command(1, "diff", file, update)
        _      <- IO(assert(diff.contains("V303") && diff.contains("Shared.Types.Count"), diff))
        _      <- command(0, "emit-migration", file, update, spec, "--out", out.toString)
        source <- Samples.read(out.resolve("JobMigrationV1ToV2.scala").toString)
      yield assert(
        source.contains("Current.Units(") && source.contains("opaque type Count"),
        source
      )

  test("a lock symlink cannot authorize a build or redirect an update"):
    Samples.scratch.use: folder =>
      for
        file  <- setup(folder, process)
        _     <- command(0, "lock", file)
        saved <- Samples.read(file + ".lock")
        _ <- IO.blocking:
               val lock = Path.of(file + ".lock")
               Files.createSymbolicLink(lock, Files.move(lock, folder.resolve("external")))
        error   <- command(1, "check", file)
        refusal <- command(4, "lock", file)
        _       <- Samples.read(folder.resolve("external").toString).assertEquals(saved)
      yield
        assert(error.contains("V126"), error)
        assert(refusal.contains("symbolic link"), refusal)

  test("a process without imports still uses the plain source hash"):
    Samples.scratch.use: folder =>
      val code = process.replace(
        "import Shared.Events version 1 { Feed as Input }",
        "type Count = Int[1..7] source Input = Open(import: Count)"
      )
      for
        file   <- setup(folder, code)
        _      <- command(0, "lock", file)
        output <- command(0, "inspect", file)
        _      <- IO.blocking(assert(!Files.exists(Path.of(file + ".lock"))))
      yield assert(output.contains("SHA-256 " + vow.syntax.Parser.digest(code)), output)

  test("a port from another library needs explicit migration even with identical fields"):
    Samples.scratch.use: folder =>
      val current =
        process.replace("App version 1", "App version 2").replace("Shared.Events", "Shared.Mirror")
      val spec   = folder.resolve("mapping.vow")
      val header = "edition 1 module Test.App version 1 -> 2 process Job"
      for
        file <- setup(folder, process)
        _ <- IO.blocking(Files.writeString(
               folder.resolve("Shared/Mirror.v1.vow"),
               inputs.replace("Shared.Events", "Shared.Mirror")
             ))
        update  <- IO.blocking(Files.writeString(folder.resolve("new.vow"), current).toString)
        _       <- command(0, "lock", file)
        _       <- command(0, "lock", update)
        diff    <- command(1, "diff", file, update)
        _       <- IO.blocking(Files.writeString(spec, header + " {}"))
        missing <- command(1, "diff", file, update, "--migration", spec.toString)
        _ <- IO.blocking(Files.writeString(
               spec,
               header + " { source Input.Open(import) -> Input.Open(import) }"
             ))
        check <- command(0, "diff", file, update, "--migration", spec.toString)
      yield
        assert(diff.contains("V303"), diff)
        assert(missing.contains("V306"), missing)
        assert(check.contains("survive the migration."), check)
