package vowfox.dafny

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.parser.testutil.SpecFixtures

import java.nio.file.Files
import java.nio.file.Path as JPath
import java.nio.file.Paths

class GeneratorGoldenTest extends CatsEffectSuite:

  private val goldenDir: JPath = Paths.get("fixtures/golden/dafny")

  private val fixtures: List[String] = List("safe_counter", "url_shortener", "todo_list")

  fixtures.foreach: name =>
    test(s"Dafny skeleton matches golden — $name"):
      for
        ir    <- SpecFixtures.loadIR(name)
        result = Generator.generate(ir)
        emitted = result.fold(
                    err => fail(s"Generator failed for $name: ${err.message}"),
                    _.text
                  )
        _ <- SpecFixtures.checkGolden(goldenDir.resolve(s"$name.dfy"), emitted)
      yield ()

  test("executable email examples match the generated predicates"):
    val source = """service Emails {
      |  type Standard = String where isValidEmail(value)
      |  type Account = String where value matches /^[^@]+@[^@]+\.[^@]+$/
      |  operation Read {
      |    input: x: Standard, y: Account
      |    requires: true
      |    ensures: true
      |  }
      |}""".stripMargin
    for
      ir       <- SpecFixtures.buildFromSource("emails", source)
      golden   <- IO.blocking(Files.readString(goldenDir.resolve("email.dfy")))
      generated = Generator.generate(ir).fold(err => fail(err.message), identity)
    yield
      assert(generated.text.contains(golden), generated.text)
      assertEquals(
        generated.methods.flatMap(_.requiresClauses),
        List("StandardWhere(x)", "AccountWhere(y)")
      )
