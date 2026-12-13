package vowfox.testgen

import cats.effect.IO

class BehavioralGuardedTransitionTest extends BehavioralTestSupport:

  private def counterSpec(guard: String, fields: String = "", declarations: String = ""): String =
    s"""|service Demo {
        |  enum Phase { LOW, HIGH }
        |  $declarations
        |  entity Counter {
        |    id: Int
        |    phase: Phase
        |    $fields
        |  }
        |  state { counters: Int -> lone Counter }
        |  transition CounterLifecycle {
        |    entity: Counter
        |    field: phase
        |    LOW -> HIGH via Promote when $guard
        |  }
        |  operation Promote {
        |    input: id: Int
        |    requires: id in counters
        |    ensures: counters'[id].phase = HIGH
        |  }
        |  conventions {
        |    Promote.http_method = "POST"
        |    Promote.http_path = "/counters/{id}/promote"
        |  }
        |}
        |""".stripMargin

  private val tier    = "enum Tier { GOLD, SILVER }"
  private val twoInts = "a: Int b: Int"

  private def positive(spec: String): IO[GeneratedTest] =
    loadProfiledFromSpec(spec).map: profiled =>
      val out = Behavioral.emitFor(profiled)
      out.tests
        .find(_.name == "test_promote_transition_low_to_high")
        .getOrElse(fail(s"missing positive; tests=${out.tests.map(_.name)}; skips=${out.skips}"))

  test("#152: numeric > guard yields row[a] = row[b] + 1 fix-up"):
    val spec = counterSpec("a > b", twoInts)
    positive(spec).map: pos =>
      assert(pos.body.contains("row[\"a\"] = row[\"b\"] + 1"), s"body=${pos.body}")

  test("alternative edges with the same destination produce a single positive test"):
    val spec = """service Demo {
      |  enum Phase { LOW, HIGH }
      |  entity Counter { id: Int phase: Phase }
      |  state { counters: Int -> lone Counter }
      |  transition First { entity: Counter field: phase LOW -> HIGH via Promote }
      |  transition Second { entity: Counter field: phase LOW -> HIGH via Promote when true }
      |  operation Promote {
      |    input: id: Int
      |    requires: id in counters
      |    ensures: counters'[id].phase = HIGH
      |  }
      |  conventions {
      |    Promote.http_method = "POST"
      |    Promote.http_path = "/counters/{id}/promote"
      |  }
      |}""".stripMargin
    loadProfiledFromSpec(spec).map: profiled =>
      val out = Behavioral.emitFor(profiled)
      assertEquals(out.tests.count(_.name == "test_promote_transition_low_to_high"), 1)

  test("#152: enum equality guard yields row[a] = \"VALUE\" fix-up"):
    val spec = counterSpec("tier = GOLD", "tier: Tier", declarations = tier)
    positive(spec).map: pos =>
      assert(pos.body.contains("row[\"tier\"] = \"GOLD\""), s"body=${pos.body}")

  test("#152: conjunction recognized when both sides are recognized shapes"):
    val spec = counterSpec("a > b and tier = GOLD", "tier: Tier a: Int b: Int", declarations = tier)
    positive(spec).map: pos =>
      assert(pos.body.contains("row[\"a\"] = row[\"b\"] + 1"), s"body=${pos.body}")
      assert(pos.body.contains("row[\"tier\"] = \"GOLD\""), s"body=${pos.body}")

  List(
    ("#152: unrecognized guard shape still skips with recognizer-doc reason", "a + 1 > b"),
    (
      "#156 R1: cyclic dependency in conjunction (a > b and b > a) skips with recognizer reason",
      "a > b and b > a"
    )
  ).foreach: (name, guard) =>
    test(name):
      loadProfiledFromSpec(counterSpec(guard, twoInts)).map: profiled =>
        val out = Behavioral.emitFor(profiled)
        val skip = out.skips
          .find(s => s.operation == "Promote" && s.kind.startsWith("transition["))
          .getOrElse(fail(s"expected guard skip for $guard; skips=${out.skips}"))
        assert(skip.reason.contains("seed-dict recognizer"), skip.reason)
        assert(!skip.reason.contains("#152"), s"closed-issue ref leaked; reason=${skip.reason}")

  test("#152: transition-field guard matching `from` is auto-satisfied (no extra fix)"):
    val spec = counterSpec("phase = LOW")
    positive(spec).map: pos =>
      val mutationLineCount = pos.body.linesIterator
        .count(l =>
          l.trim.startsWith("row[") && !l.trim.startsWith("row = dict")
        )
      assertEquals(
        mutationLineCount,
        1,
        s"only the `row[\"phase\"] = \"LOW\"` step-3 line; body=${pos.body}"
      )

  test("#152: transition-field guard contradicting `from` is rejected (skipped)"):
    val spec = counterSpec("phase = HIGH")
    loadProfiledFromSpec(spec).map: profiled =>
      val out  = Behavioral.emitFor(profiled)
      val skip = out.skips.find(s => s.operation == "Promote" && s.kind.startsWith("transition["))
      assert(
        skip.nonEmpty,
        s"expected skip when guard contradicts rule's from; got=${out.skips}"
      )

  test("#152: not-none guard yields if-None anchor for Option[DateTime]"):
    val spec =
      """|service Demo {
         |  enum Phase { OPEN, CLOSED }
         |  entity Ticket {
         |    id: Int
         |    phase: Phase
         |    closed_at: Option[DateTime]
         |  }
         |  state {
         |    tickets: Int -> lone Ticket
         |  }
         |  transition TicketLifecycle {
         |    entity: Ticket
         |    field: phase
         |    OPEN -> CLOSED via Close when closed_at != none
         |  }
         |  operation Close {
         |    input: id: Int
         |    requires: id in tickets
         |    ensures: tickets'[id].phase = CLOSED
         |  }
         |  conventions {
         |    Close.http_method = "POST"
         |    Close.http_path   = "/tickets/{id}/close"
         |  }
         |}
         |""".stripMargin
    loadProfiledFromSpec(spec).map: profiled =>
      val out = Behavioral.emitFor(profiled)
      val pos = out.tests
        .find(_.name == "test_close_transition_open_to_closed")
        .getOrElse(fail(s"missing positive; tests=${out.tests.map(_.name)}; skips=${out.skips}"))
      assert(
        pos.body.contains("if row[\"closed_at\"] is None: row[\"closed_at\"] ="),
        s"body=${pos.body}"
      )

  // ---------- #152 round 2: extended recognizer ----------

  List(
    ("#152 ext: #tags > 2 yields a 3-element list literal", "#tags > 2", """["x0", "x1", "x2"]"""),
    ("#152 ext: #tags >= 1 yields a 1-element list literal", "#tags >= 1", """["x0"]"""),
    ("#152 ext: #tags = 0 yields the empty list", "#tags = 0", "[]"),
    (
      "#152 ext: literal in <field> yields list-append fix-up",
      """"URGENT" in tags""",
      """list(row["tags"]) + ["URGENT"]"""
    )
  ).foreach: (name, guard, expected) =>
    test(name):
      positive(cardinalitySpec.replace("GUARD", guard)).map: pos =>
        assert(pos.body.contains(s"""row["tags"] = $expected"""), s"body=${pos.body}")

  test("#152 ext: a > <int_literal> yields row[a] = literal + 1"):
    val spec = counterSpec("score > 10", "score: Int")
    positive(spec).map: pos =>
      assert(pos.body.contains("row[\"score\"] = 10 + 1"), s"body=${pos.body}")

  test("#152 ext: not (a > b) reduces via De Morgan to a <= b"):
    val spec = counterSpec("not (a > b)", twoInts)
    positive(spec).map: pos =>
      assert(pos.body.contains("row[\"a\"] = row[\"b\"]"), s"body=${pos.body}")

  test("#152 ext: a = none on Option field yields row[a] = None"):
    val spec =
      """|service Demo {
         |  enum Phase { OPEN, ARCHIVED }
         |  entity Ticket {
         |    id: Int
         |    phase: Phase
         |    closed_at: Option[DateTime]
         |  }
         |  state {
         |    tickets: Int -> lone Ticket
         |  }
         |  transition TicketLifecycle {
         |    entity: Ticket
         |    field: phase
         |    OPEN -> ARCHIVED via Archive when closed_at = none
         |  }
         |  operation Archive {
         |    input: id: Int
         |    requires: id in tickets
         |    ensures: tickets'[id].phase = ARCHIVED
         |  }
         |  conventions {
         |    Archive.http_method = "POST"
         |    Archive.http_path   = "/tickets/{id}/archive"
         |  }
         |}
         |""".stripMargin
    loadProfiledFromSpec(spec).map: profiled =>
      val out = Behavioral.emitFor(profiled)
      val pos = out.tests
        .find(_.name == "test_archive_transition_open_to_archived")
        .getOrElse(fail(s"missing positive; tests=${out.tests.map(_.name)}; skips=${out.skips}"))
      assert(pos.body.contains("row[\"closed_at\"] = None"), s"body=${pos.body}")

  // ---------- #152 PR #156 review round ----------

  test("#156 R1: a > b and b > c emits writes in dependency order (b before a)"):
    val spec = counterSpec("a > b and b > c", "a: Int b: Int c: Int")
    positive(spec).map: pos =>
      val body = pos.body
      val bIdx = body.indexOf("row[\"b\"] = row[\"c\"] + 1")
      val aIdx = body.indexOf("row[\"a\"] = row[\"b\"] + 1")
      assert(bIdx > 0 && aIdx > bIdx, s"b-write must precede a-write; b@$bIdx a@$aIdx; body=$body")

  test("#156 R5: literal in Option[Set[X]] adds None-anchor before list arithmetic"):
    val spec =
      """|service Demo {
         |  enum Phase { LOW, HIGH }
         |  entity Item {
         |    id: Int
         |    phase: Phase
         |    tags: Option[Set[String]]
         |  }
         |  state {
         |    items: Int -> lone Item
         |  }
         |  transition ItemLifecycle {
         |    entity: Item
         |    field: phase
         |    LOW -> HIGH via Promote when "URGENT" in tags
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
    positive(spec).map: pos =>
      assert(
        pos.body.contains("if row[\"tags\"] is None: row[\"tags\"] = []"),
        s"expected None-anchor for Option[Set]; body=${pos.body}"
      )
      val anchorIdx = pos.body.indexOf("if row[\"tags\"] is None")
      val appendIdx = pos.body.indexOf("row[\"tags\"] = list(row[\"tags\"])")
      assert(
        anchorIdx > 0 && appendIdx > anchorIdx,
        s"None-anchor must precede list arithmetic; body=${pos.body}"
      )

  test("#156 R2: aliased Option type detected by isOptionalType — no list crash"):
    val spec =
      """|service Demo {
         |  type Maybe = Option[Set[String]]
         |  enum Phase { LOW, HIGH }
         |  entity Item {
         |    id: Int
         |    phase: Phase
         |    tags: Maybe
         |  }
         |  state {
         |    items: Int -> lone Item
         |  }
         |  transition ItemLifecycle {
         |    entity: Item
         |    field: phase
         |    LOW -> HIGH via Promote when "URGENT" in tags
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
    positive(spec).map: pos =>
      assert(
        pos.body.contains("if row[\"tags\"] is None: row[\"tags\"] = []"),
        s"expected None-anchor for aliased Option[Set]; body=${pos.body}"
      )

  test("a disabled edge emits a rejection check that compares state"):
    val spec = """service Demo {
      |  enum Phase { LOW, HIGH }
      |  entity Counter { id: Int phase: Phase }
      |  state { counters: Int -> lone Counter }
      |  transition Lifecycle {
      |    entity: Counter
      |    field: phase
      |    LOW -> HIGH via Promote when false
      |  }
      |  operation Promote {
      |    input: id: Int
      |    requires: id in counters
      |    ensures: counters'[id].phase = HIGH
      |  }
      |  conventions {
      |    Promote.http_method = "POST"
      |    Promote.http_path = "/counters/{id}/promote"
      |  }
      |}""".stripMargin
    loadProfiledFromSpec(spec).map: service =>
      val out = Behavioral.emitFor(service)
      val test = out.tests.find(_.name == "test_promote_transition_illegal_from_low")
        .getOrElse(fail(out.skips.toString))
      assert(test.body.contains("assert state_snapshot(_INT_KEYED_STATE) == pre_state"))
      assert(!out.tests.exists(_.name == "test_promote_transition_low_to_high"))
