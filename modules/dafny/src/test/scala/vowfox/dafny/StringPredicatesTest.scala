package vowfox.dafny

import munit.CatsEffectSuite
import vowfox.convention.testutil.SpecFixtures

class StringPredicatesTest extends CatsEffectSuite:

  List(
    "the preamble's URI rule"   -> "isValidURI(value)",
    "the preamble's email rule" -> "isValidEmail(value)",
    "an ASCII character class"  -> "value matches /^[0-9A-F]+$/"
  ).foreach: (name, condition) =>
    test(s"emit an executable predicate for $name"):
      generate(condition).map: result =>
        val out         = result.toOption.getOrElse(fail(s"$result"))
        val definitions = out.methods.head.predicateDefinitions
        assert(definitions.contains("forall i"), definitions)
        assert(!definitions.contains("  true"), definitions)

  List(
    "value matches /^(ab|cd)+$/"                            -> "unsupported Dafny regex",
    "value matches /^[a-z]+$/ and value matches /^[a-z]*$/" -> "same Dafny regex name",
    "custom(value)"                                         -> "unsupported Dafny external custom"
  ).foreach: (condition, reason) =>
    test(s"refuse unproved string conditions: $condition"):
      generate(condition).map: result =>
        assert(result.left.exists(_.message.contains(reason)), result.toString)

  test("a local predicate uses its own pattern, independent of its name"):
    generate("isValidURI(value)", "predicate isValidURI(x: String) = x matches /^[0-9]+$/").map:
      result =>
        val out = result.toOption.getOrElse(fail(s"$result"))
        assert(out.text.contains("'0' <= s[i] <= '9'"))
        assert(!out.text.contains("http://"))

  test("a local alias refinement changes the cache key even without external predicates"):
    for
      first  <- generate("len(value) > 2")
      second <- generate("len(value) > 3")
    yield
      def definitions(out: Either[DafnyError, DafnyOutput]) =
        out.toOption.flatMap(_.methods.headOption).map(_.predicateDefinitions).getOrElse(fail(
          out.toString
        ))
      assert(definitions(first).contains("predicate TextWhere"))
      assertNotEquals(definitions(first), definitions(second))

  private def generate(condition: String, local: String = "") =
    SpecFixtures.buildFromSource(
      "strings",
      s"""service Strings {
      |  $local
      |  predicate custom(x: String) = len(x) > 2
      |  type Text = String where $condition
      |  operation Echo {
      |    input: x: Text
      |    output: y: String
      |    ensures: y = x
      |  }
      |}""".stripMargin
    ).map(Generator.generate)
