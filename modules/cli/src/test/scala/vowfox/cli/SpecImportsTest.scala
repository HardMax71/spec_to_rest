package vowfox.cli

import cats.effect.IO
import io.circe.parser.parse
import munit.CatsEffectSuite
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.parser.Builder
import vowfox.parser.Parse
import vowfox.parser.SpecLoader

import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import scala.util.Using

class SpecImportsTest extends CatsEffectSuite:
  private val log = Logger.fromFlags(verbose = false, quiet = true)

  private def withFiles(sources: (String, String)*)(run: Path => IO[Unit]): IO[Unit] =
    IO.blocking(Files.createTempDirectory("vowfox-imports-").toRealPath()).bracket { dir =>
      IO.blocking {
        sources.foreach { (file, source) =>
          val path = dir.resolve(file)
          val _    = Files.createDirectories(path.getParent)
          val _    = Files.writeString(path, source)
        }
      } >> run(dir)
    } { dir =>
      IO.blocking:
        Using.resource(Files.walk(dir)): files =>
          files.sorted(java.util.Comparator.reverseOrder()).forEach(Files.delete)
    }

  private def capture(run: PrintStream => IO[ExitStatus]): IO[(ExitStatus, String)] =
    val buffer = new ByteArrayOutputStream()
    val out    = new PrintStream(buffer, true, "UTF-8")
    run(out).map(status => status -> buffer.toString("UTF-8")).guarantee(IO(out.close()))

  test("check, inspect, verify and compile see one service with imported declarations"):
    withFiles(
      "shared/model.spec" -> """service Shared {
        |  type CopyId = Int where value > 0
        |  entity Book { id: CopyId }
        |  state { privateCount: Int }
        |  operation Private { requires: true ensures: true }
        |}""".stripMargin,
      "main.spec" -> """import "shared/model.spec"
        |service Library {
        |  operation Next {
        |    input: id: CopyId
        |    output: nextId: Int
        |    requires: id > 0
        |    ensures: nextId = id + 1
        |  }
        |}""".stripMargin
    ): dir =>
      val spec    = dir.resolve("main.spec").toString
      val out     = dir.resolve("generated")
      val verify  = VerifyOptions(10000L, false, None, json = true)
      val compile = CompileOptions("python-fastapi-postgres", out.toString, withTests = false)
      for
        _         <- Check.run(spec, log).assertEquals(ExitStatus.Ok)
        inspected <- capture(Inspect.run(spec, InspectFormat.Json, log, _))
        verified  <- capture(Verify.run(spec, verify, log, _))
        _         <- Compile.run(spec, compile, log).assertEquals(ExitStatus.Ok)
        api       <- IO.blocking(Files.readString(out.resolve("openapi.yaml")))
      yield
        assertEquals(inspected._1, ExitStatus.Ok)
        assert(inspected._2.contains("CopyId"))
        assert(!inspected._2.contains("privateCount"))
        assert(!inspected._2.contains("Private"))
        assertEquals(verified._1, ExitStatus.Ok)
        val json = parse(verified._2).fold(throw _, identity).hcursor
        assertEquals(json.get[Boolean]("ok").toOption, Some(true))
        val warning = json.downField("validationDiagnostics").downArray.downField("primarySpan")
        assertEquals(
          warning.get[String]("file").toOption,
          Some(dir.resolve("shared/model.spec").toString)
        )
        assertEquals(warning.get[Int]("startLine").toOption, Some(3))
        assert(api.contains("Book"))
        assert(!api.contains("Private"))

  test("diamonds load once, resolve from the importer and flatten inheritance after merging"):
    withFiles(
      "base.spec" -> """service Shared {
        |  type CopyId = Int where value > 0
        |  entity Base { id: CopyId }
        |  enum Status { READY, LOST }
        |  function increment(x: Int): Int = x + 1
        |  predicate positive(x: Int) = increment(x) > 1
        |}""".stripMargin,
      "models/book.spec" -> """import "../base.spec"
        |service Models { entity Book extends Base { status: Status } }""".stripMargin,
      "also.spec" -> """import "./base.spec" service Other {}""",
      "main.spec" -> """import "models/book.spec" import "also.spec" import "base.spec"
        |service Library { operation Next { input: x: Int requires: positive(x) ensures: true } }""".stripMargin
    ): dir =>
      val spec = dir.resolve("main.spec").toString
      Check.run(spec, log).assertEquals(ExitStatus.Ok) >>
        SpecLoader.load(spec).map: loaded =>
          val ir = loaded.value.fold(errs => fail(errs.toString), identity)
          assertEquals(svcTypeAliases(ir).map(talName), List("CopyId"))
          assertEquals(svcEnums(ir).map(enmName), List("Status"))
          assertEquals(svcEntities(ir).map(entName), List("Base", "Book"))
          val child =
            svcEntities(ir).find(e => entName(e) == "Book").getOrElse(fail("missing Book"))
          assertEquals(entFields(child).map(fldName).toSet, Set("id", "status"))
          assertEquals(svcFunctions(ir).map(fncName), List("increment"))
          assertEquals(svcPredicates(ir).count(p => prdName(p) == "positive"), 1)
          assertEquals(svcPredicates(ir).count(p => prdName(p) == "isValidURI"), 1)

  List(
    ("missing", """import "missing.spec" service Shared {}""", "File not found", "missing.spec"),
    ("cycle", """import "../main.spec" service Shared {}""", "Import cycle", "main.spec"),
    (
      "conflict",
      "service Shared { enum Code { ON } }",
      "Conflicting declaration 'Code'",
      "lib/shared.spec"
    ),
    ("capture", "service Shared { predicate bad() = count > 0 }", "cannot capture", "count"),
    (
      "field type",
      "service Shared { entity Item { code: Option[Code] } }",
      "cannot capture type",
      "Code"
    ),
    (
      "parent",
      "service Shared { entity Item extends Code { id: Int } }",
      "cannot capture type",
      "Code"
    ),
    ("alias", "service Shared { type Local = Code }", "cannot capture type", "Code"),
    (
      "function result",
      "service Shared { function id(x: Int): Code = x }",
      "cannot capture type",
      "Code"
    ),
    (
      "parameter",
      "service Shared { predicate valid(x: Code) = true }",
      "cannot capture type",
      "Code"
    ),
    (
      "constructor",
      "service Shared { predicate bad() = Order { id = 1 }.id = 1 }",
      "cannot capture type",
      "Order"
    ),
    (
      "wrong return type",
      "service Shared { function twice(n: Int): Bool = n + n }",
      "L01",
      "twice"
    ),
    ("syntax", "service Shared { type Code = }", "parse", "shared.spec")
  ).foreach: (name, nested, expected, detail) =>
    test(s"import failure reports origin and span for $name"):
      withFiles(
        "main.spec" -> """import "lib/shared.spec"
          |service Root { type Code = Int entity Order { id: Int } state { count: Int } }""".stripMargin,
        "lib/shared.spec" -> s"\n$nested"
      ): dir =>
        val spec   = dir.resolve("main.spec").toString
        val verify = VerifyOptions(10000L, false, None, json = true)
        capture(Verify.run(spec, verify, log, _)).map: (status, text) =>
          assertEquals(status, ExitStatus.Violations)
          val json     = parse(text).fold(throw _, identity).hcursor
          val issue    = json.downField("validationDiagnostics").downArray
          val span     = issue.downField("primarySpan")
          val location = span.get[String]("file").getOrElse(spec)
          val message  = issue.get[String]("message").getOrElse("")
          assert(message.contains(expected) || issue.get[String]("code").contains(expected), text)
          assert(message.contains(detail) || location.contains(detail), text)
          assertEquals(span.get[Int]("startLine").toOption, Some(2))
          if name == "conflict" then
            assertEquals(location, spec)
            assert(message.contains("lib/shared.spec:2:"), text)
          else assertEquals(location, dir.resolve("lib/shared.spec").toString)

  test("identical coordinates in two imported files keep their own origins"):
    withFiles(
      "main.spec" -> """import "one.spec" import "two.spec" service Main {}""",
      "one.spec"  -> "service One { entity Foo { id: Int } }",
      "two.spec"  -> "service Two { entity Bar { id: Int } }"
    ): dir =>
      SpecLoader.load(dir.resolve("main.spec").toString).map: loaded =>
        val ir    = loaded.value.fold(errs => fail(errs.toString), identity)
        val spans = svcEntities(ir).flatMap(entSpan)
        assertEquals(spans.distinct.size, 1)
        assertEquals(
          spans.flatMap(loaded.files.fileFor),
          List("one.spec", "two.spec").map(dir.resolve(_).toString)
        )

  test("shared declarations cannot depend on unrelated sibling imports"):
    withFiles(
      "main.spec" -> """import "a.spec" import "b.spec" service Main {}""",
      "a.spec"    -> "service A { predicate ready(x: Int) = positive(x) }",
      "b.spec"    -> "service B { predicate positive(x: Int) = x > 0 }"
    ): dir =>
      SpecLoader.load(dir.resolve("main.spec").toString).map: loaded =>
        assert(loaded.value.left.exists(_.exists(_.message.contains("positive"))))

  test("import paths must be relative and refer to files"):
    withFiles(
      "absolute.spec"  -> """import "/nonexistent.spec" service Main {}""",
      "directory.spec" -> """import "." service Main {}"""
    ): dir =>
      for
        absolute  <- SpecLoader.load(dir.resolve("absolute.spec").toString)
        directory <- SpecLoader.load(dir.resolve("directory.spec").toString)
      yield
        assert(absolute.value.left.exists(_.exists(_.message.contains("relative import"))))
        assert(directory.value.left.exists(_.exists(_.message.contains("regular spec file"))))

  test("single-file inputs reject imports without looking up their paths"):
    val source = """import "missing.spec" service Main {}"""
    withFiles("main.spec" -> source): dir =>
      for
        hosted <- SpecLoader.load(dir.resolve("main.spec").toString, allowImports = false)
        parsed <- Parse.parseSpec(source)
        single <- Builder.buildIR(parsed.fold(e => fail(e.toString), identity).tree)
      yield
        assert(hosted.value.left.exists(_.exists(_.message.contains("single-file"))))
        assert(single.left.exists(_.message.contains("file resolver")))

  test("cyclic state aliases produce a diagnostic during route validation"):
    val source =
      """service Example {
        |  type A = B
        |  type B = A
        |  state { n: A }
        |  operation Inc { input: x: B ensures: n' = n }
        |}""".stripMargin
    withFiles("single.spec" -> source): dir =>
      val spec = dir.resolve("single.spec").toString
      val opts = VerifyOptions(10000L, false, None, json = true)
      capture(Verify.run(spec, opts, log, _)).map: (status, text) =>
        assertEquals(status, ExitStatus.Violations)
        val issue =
          parse(text).fold(throw _, identity).hcursor.downField("validationDiagnostics").downArray
        assertEquals(issue.get[String]("code").toOption, Some("L01"))
        assertEquals(issue.downField("primarySpan").get[Int]("startLine").toOption, Some(3))

  test("duplicate declarations in a single file report both locations"):
    withFiles("single.spec" -> "service Main {\n type Id = Int\n type Id = String\n}"): dir =>
      val path = dir.resolve("single.spec").toString
      SpecLoader.load(path).map: loaded =>
        val problem =
          loaded.value.swap.toOption.flatMap(_.headOption).getOrElse(fail("Duplicate Id accepted"))
        assert(problem.message.contains(s"$path:2:"), problem.message)
        assert(problem.span.exists { case SpanT(line, _, _, _) => line == BigInt(3) })

  test("an imported model can refer to every grammar primitive"):
    withFiles(
      "model.spec" -> """service Model {
        |  type Delay = Duration
        |  predicate ordered() = all i: Int | i <= i
        |  entity Task { id: UUID name: String active: Bool size: Int cost: Float at: DateTime delay: Duration }
        |  function echo(x: Duration): Duration = x
        |}""".stripMargin,
      "main.spec" -> """import "model.spec" service Main {}"""
    ): dir =>
      SpecLoader.load(dir.resolve("main.spec").toString).map: loaded =>
        assert(loaded.value.isRight, loaded.value.toString)

  private def dafnyFailure(dir: Path): IO[String] =
    SpecLoader.load(dir.resolve("main.spec").toString).map: loaded =>
      val ir = loaded.value.fold(errs => fail(errs.toString), identity)
      val err = vowfox.dafny.Generator.generate(ir).swap.toOption.getOrElse(fail(
        "Expected a translation error"
      ))
      Check.dafnyError(err, loaded.files)

  test("Dafny translation failures retain the imported declaration's location"):
    withFiles(
      "model.spec" -> "service Model {\n type Code = String where value matches /^(ab|cd)+$/\n}",
      "main.spec"  -> """import "model.spec" service Main { operation Read { input: x: Code requires: true ensures: true } }"""
    ): dir =>
      val spec = dir.resolve("main.spec").toString
      for
        _       <- Check.run(spec, log).assertEquals(ExitStatus.Ok)
        _       <- Inspect.run(spec, InspectFormat.Dafny, log).assertEquals(ExitStatus.Translator)
        message <- dafnyFailure(dir)
      yield assert(message.contains("model.spec:2:"), message)

  test("colliding Dafny regex names report both files"):
    withFiles(
      "first.spec"  -> "service First {\n type FirstCode = String where value matches /^[a-z]+$/\n}",
      "second.spec" -> "service Second {\n type SecondCode = String where value matches /^[a-z]*$/\n}",
      "main.spec"   -> """import "first.spec" import "second.spec" service Main {}"""
    ): dir =>
      dafnyFailure(dir).map: message =>
        assert(message.contains("first.spec:2:"), message)
        assert(message.contains("second.spec:2:"), message)
