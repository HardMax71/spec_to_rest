package vowfox.verify.z3

import munit.CatsEffectSuite
import vowfox.ir.generated.VowfoxGenerated.svcOperations
import vowfox.parser.testutil.SpecFixtures

class CardinalityDeltaTest extends CatsEffectSuite:

  List(
    ("insert", "k not in entries", "+ {k -> 42}", Some(1)),
    ("delete", "k in entries", "- {k}", Some(-1)),
    ("nested key", "k + 1 in entries", "- {k + 1}", Some(-1)),
    ("different key", "k in entries", "- {other}", None),
    ("wrong guard", "k not in entries", "- {k}", None),
    ("repeated key", "k in entries", "- {k, k}", Some(-1)),
    ("possibly equal inputs", "k in entries and other in entries", "- {k, other}", None),
    ("different literals", "1 in entries and 2 in entries", "- {1, 2}", Some(-2)),
    ("missing membership", "1 in entries", "- {1, 2}", None)
  ).foreach: (name, guard, update, expected) =>
    test(s"cardinality delta for $name"):
      val source = s"""service Inventory {
        |  state { entries: Int -> lone Int }
        |  operation Change {
        |    input: k: Int, other: Int
        |    requires: $guard
        |    ensures: entries' = pre(entries) $update
        |  }
        |}""".stripMargin
      SpecFixtures.buildFromSource(name, source).map: ir =>
        val change = svcOperations(ir).headOption.getOrElse(fail("Change operation missing"))
        assertEquals(Translator.detectCardinalityDelta(change, "entries"), expected)
