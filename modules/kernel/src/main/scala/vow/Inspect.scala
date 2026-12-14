package vow

object Inspect:
  def apply(plan: Plan): String =
    val schema   = plan.schema
    val imports  = plan.dependencies.map(pin => "import " + pin.render)
    val bindings = schema.aliases.toList.sortBy(_._1).map((kind, local) => s"  $local = $kind")
    val types = schema.domains.toList.sortBy(_._1).map:
      case (kind, Domain.Instant) => s"instant $kind"
      case (kind, Domain.Key)     => s"key $kind"
      case (kind, domain)         => s"type $kind = ${domain.describe}"
    def declarations(group: String, shapes: List[Shape]): List[String] =
      shapes.map: shape =>
        val fields = shape.fields.map(field => s"${field.name}: ${field.kind}")
        val args   = if fields.isEmpty then "" else fields.mkString("(", ", ", ")")
        val owner  = shape.owner.fold("")(port => s" | from $port")
        s"$group ${shape.name}$args$owner"

    val handlers  = plan.rules.filterNot(_.expectation)
    val routes    = handlers.map(_.route).distinct
    val automatic = (schema.states.size.toLong + 1) * schema.inputs.size - routes.size
    val lines = plan.rules.groupBy(_.route).toList.sortBy(_._1.label).map: (route, rules) =>
      val refs = rules.map: rule =>
        val role =
          if rule.expectation then "expect" else if rule.tests.isEmpty then "on" else "when"
        s"$role line ${rule.at.line}"
      s"  ${route.label} | ${refs.mkString(", ")}"
    val used   = handlers.map(_.route.input).toSet
    val unused = schema.inputs.filterNot(used).map(s => s"  No handler for ${s.name}")
    val header = List(
      s"TYPED | ${plan.module.text} v${plan.version} | process ${plan.process} by ${schema.key}",
      s"SHA-256 ${plan.digest}",
      "Rules and expectations have not been verified. Run vow check.",
      ""
    )
    val examples = plan.scenarios.flatMap(s =>
      s.name.map(n => s"expect ${n.text} | ${s.steps.size} steps | line ${n.at.line}")
    )
    val footer = List(
      s"otherwise reject ${plan.fallback} | line ${plan.fallbackAt.line} | $automatic pairs without a handler"
    )
    (header ++ imports ++ bindings ++ types ++ declarations("state", schema.states) ++ declarations(
      "source",
      schema.inputs
    ) ++
      declarations("sink", schema.requests) ++ List(
        "",
        "State / event"
      ) ++ lines ++ unused ++ footer ++ plan.commitments.map(_.describe) ++ plan.journal.map(
        _.describe
      ) ++ examples ++
      plan.histories.map(h => s"history ${h.label} | ${h.steps.size} steps")).mkString("\n")
