package vowfox.testgen

private[testgen] object ItemPromotion:
  val withMapInput: String =
    spec("payload: Map[String, Int]", "POST")

  def spec(input: String, method: String, query: Option[String] = None): String =
    val queryRule = query.fold("")(name => s"Promote.http_query = \"$name\"")
    s"""|service Demo {
        |  enum Phase { LOW, HIGH }
        |  entity Item {
        |    id: Int
        |    phase: Phase
        |  }
        |  state {
        |    items: Int -> lone Item
        |  }
        |  transition ItemLifecycle {
        |    entity: Item
        |    field: phase
        |    LOW -> HIGH via Promote
        |  }
        |  operation Promote {
        |    input: id: Int, $input
        |    requires: id in items
        |    ensures: items'[id].phase = HIGH
        |  }
        |  conventions {
        |    Promote.http_method = "$method"
        |    Promote.http_path   = "/items/{id}/promote"
        |    $queryRule
        |  }
        |}
        |""".stripMargin

class BehavioralViaOpTest extends BehavioralTestSupport:

  List(
    (
      "#155: inline spec — guardless via with body input emits positive with @given(value=…)",
      ItemPromotion.spec("value: Int", "POST"),
      "value",
      "@given(row=strategy_item(), value=st.integers(min_value=-2147483648, max_value=2147483647))\n",
      "response = client.post(f\"/items/{seeded_id}/promote\", json={\"value\": value})\n"
    ),
    (
      "#155: inline spec — query input routed to params={…}",
      ItemPromotion.spec("q: String", "GET", query = Some("q")),
      "q",
      "@given(row=strategy_item(), q=",
      "response = client.get(f\"/items/{seeded_id}/promote\", params={\"q\": q})\n"
    )
  ).foreach: (name, spec, argument, strategy, request) =>
    test(name):
      loadProfiledFromSpec(spec).map: profiled =>
        val out = Behavioral.emitFor(profiled)
        val pos = out.tests
          .find(_.name == "test_promote_transition_low_to_high")
          .getOrElse(fail(s"missing positive; skips=${out.skips}"))
        assert(
          pos.body.contains(strategy),
          s"missing $argument strategy in @given; body=${pos.body}"
        )
        assert(
          pos.body.contains(s"def test_promote_transition_low_to_high(row, $argument):\n"),
          s"signature missing '$argument'; body=${pos.body}"
        )
        assert(pos.body.contains(request), s"missing $request in ${pos.body}")

  test("#155: inline spec — non-generable body input (Map) skips with refined reason"):
    loadProfiledFromSpec(ItemPromotion.withMapInput).map: profiled =>
      val out = Behavioral.emitFor(profiled)
      assertEquals(
        out.tests.filter(_.name.startsWith("test_promote_transition_")),
        Nil,
        "non-generable body input must skip via op"
      )
      val skip = out.skips.find(_.kind == "transition[Promote]").getOrElse(fail("missing skip"))
      assert(
        skip.reason.contains("payload") && skip.reason.contains("MapType"),
        s"skip reason should name the input and the un-generable type; got=${skip.reason}"
      )
      assert(
        !skip.reason.contains("#155"),
        s"#155 must not be cited; got=${skip.reason}"
      )
