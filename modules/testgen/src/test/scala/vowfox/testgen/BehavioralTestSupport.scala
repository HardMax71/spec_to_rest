package vowfox.testgen

import munit.CatsEffectSuite

trait BehavioralTestSupport extends CatsEffectSuite:

  protected def sensitiveInputSpec(inputName: String, conventionsBlock: String): String =
    s"""|service AuthLite {
        |  state {}
        |
        |  entity User {
        |    id: Id
        |    email: String
        |  }
        |
        |  operation Register {
        |    input: email: String, $inputName: String
        |    requires: true
        |    ensures: true
        |  }
        |
        |$conventionsBlock
        |}
        |""".stripMargin

  protected def loadProfiledFromSpec(spec: String) =
    SynthFixture.fromSource(spec)

  protected def cardinalitySpec =
    """|service Demo {
       |  enum Phase { LOW, HIGH }
       |  entity Item {
       |    id: Int
       |    phase: Phase
       |    tags: Set[String]
       |  }
       |  state {
       |    items: Int -> lone Item
       |  }
       |  transition ItemLifecycle {
       |    entity: Item
       |    field: phase
       |    LOW -> HIGH via Promote when GUARD
       |  }
       |  operation Promote {
       |    input: id: Int
       |    requires: id in items
       |    ensures: items'[id].phase = HIGH
       |  }
       |  conventions {
       |    Promote.http_method = "POST"
       |    Promote.http_path   = "/items/{id}/promote"
       |  }
       |}
       |""".stripMargin
