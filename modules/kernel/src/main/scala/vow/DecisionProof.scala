package vow

private[vow] object DecisionProof:
  private def quote(value: String): String =
    s"''$value''"

  private def list(values: Iterable[String]): String =
    values.mkString("[", ", ", "]")

  private def flag(value: Boolean): String =
    if value then "True" else "False"

  private def operand(value: Name): String =
    val raw = value.text
    if raw.startsWith("[") then
      val items = raw.drop(1).dropRight(1).split(',').toList.filter(_.nonEmpty)
      s"(Sequence ${list(items.map(quote))})"
    else s"(Word ${quote(raw)})"

  private def test(t: Source.Test): String =
    s"(${operand(t.left)}, ${quote(t.op.text)}, ${operand(t.right)})"

  private def pattern(p: Source.Pattern[Name | Source.Expression]): String =
    val fields = p.entries.map: entry =>
      val field = entry.field
      val body = entry.value match
        case Source.Expression.Calculate(a, op, b) =>
          s"Some (Arithmetic ${operand(a)} ${quote(op.text)} ${operand(b)})"
        case Source.Expression.Select(t, a, b) =>
          s"Some (Conditional ${test(t)} ${operand(a)} ${operand(b)})"
        case Source.Expression.Value(value) =>
          if field.at == value.at then "None" else s"Some (Value ${operand(value)})"
        case alias: Name =>
          if field.at == alias.at then "None" else s"Some ${quote(alias.text)}"
      s"(${quote(field.text)}, $body)"
    s"(${quote(p.name.text)}, ${list(fields)})"

  private def action(a: Source.Action): String =
    a match
      case Source.Action.Reject(reason) => s"(Deny ${quote(reason.text)})"
      case Source.Action.Move(state, requests) =>
        s"(Move ${pattern(state)} ${list(requests.map(pattern(_)))})"

  private def statement(h: Source.Handler): String =
    val other  = h.alternative.fold("None")(a => s"(Some ${action(a)})")
    val guards = list(h.tests.map(test))
    s"Rule ${flag(h.expectation)} ${pattern(h.input)} $guards ${action(h.result)} $other"

  private def words(names: List[Name]): String =
    list(names.map(n => quote(n.text)))

  private def group(d: Source.Decision, fallback: Name, types: Map[Position, String]): String =
    def optional(n: Option[Name]): String =
      n.fold("None")(id => s"(Some ${quote(id.text)})")
    val mismatch = optional(Option.when(d.mismatch.at != fallback.at)(d.mismatch))
    val checks   = list(d.requirement.toList.flatMap(_.tests).map(test))
    val refusal  = optional(d.requirement.map(_.refusal))
    val cases = d.answers match
      case m: Source.Answers.Dispatch =>
        val arms       = list(m.answers.map(arm => s"(${words(arm.labels)}, ${action(arm.result)})"))
        val firstLabel = m.answers.head.labels.head
        val kind       = types(firstLabel.at)
        s"Cases ${quote(m.subject.text)} ${words(m.args)} ${quote(kind)} $arms"
      case Source.Answers.Direct(answer) => s"Direct ${action(answer.result)}"
      case Source.Answers.Guarded(rows, otherwise) =>
        val arms  = list(rows.map(row => s"(${list(row.tests.map(test))}, ${action(row.result)})"))
        val other = otherwise.fold("None")(answer => s"(Some ${action(answer.result)})")
        s"Conditions $arms $other"
    s"Group ${pattern(d.input)} ${words(d.matching)} $mismatch $checks $refusal ($cases)"

  private def policyBody(tree: Source.ChoiceTree): String =
    val arms = list(tree.arms.map: arm =>
      val answer = arm.result match
        case value: Name              => "Yield " + quote(value.text)
        case child: Source.ChoiceTree => policyBody(child)
      s"(${words(arm.labels)}, $answer)"
    )
    s"Switch ${quote(tree.subject.text)} $arms"

  private def policyDefinitions(
      file: Source.File,
      plan: Plan,
      names: ScalaTarget.Names
  ): String =
    val used = plan.rules.flatMap(_.tests.collect {
      case Test(Atom.Call(p, _), _, _) => p.name
    }).toSet
    list(file.policies.zip(plan.policies).map: (source, policy) =>
      val parameters = source.params.zip(policy.parameters).map: (param, field) =>
        val binding = ScalaTarget.binding(field.name)
        s"(${quote(field.name)}, ${quote(param.kind.text)}, ${quote(binding)}, ${quote(names.typeName(field.kind))})"
      val result = quote(names.typeName(policy.output))
      s"(${quote(policy.name)}, ${list(parameters)}, ${quote(source.output.text)}, $result, ${policyBody(source.body)}, ${flag(used(policy.name))})"
    )

  private def expectations(base: String, plan: Plan): Option[ScalaTarget.Module] =
    val count = plan.rules.count(_.expectation)
    Option.when(count > 0):
      val theory = base + "_Expectations"
      val source = raw"""theory $theory
        |  imports Expectations $base
        |begin
        |
        |lemma claim_count: "length (filter is_claim rules) = $count"
        |  by code_simp
        |
        |theorem inline_claims: "checked_claims rules (snd (snd parsed))"
        |  by code_simp
        |
        |lemmas expected_action = expectations_sound[OF inline_claims]
        |lemmas expected_selection = selected_expectation[OF _ inline_claims]
        |
        |end
        |""".stripMargin
      ScalaTarget.Module(theory + ".thy", source)

  def apply(
      plan: Plan,
      module: ScalaTarget.Module,
      input: Source.File,
      text: String
  ): List[ScalaTarget.Module] =
    val name  = module.filename.stripSuffix(".scala")
    val names = new ScalaTarget.Names(plan, name)

    def layout(shapes: List[Shape]): String =
      val rows = shapes.map: shape =>
        val fields = shape.fields.map: f =>
          val optional = plan.schema.domains(f.kind) match
            case Domain.Series(_, _, opt) => opt
            case _                        => false
          val column = quote(ScalaTarget.fieldName(f))
          s"(${quote(f.name)}, $column, ${quote(names.typeName(f.kind))}, ${flag(optional)})"
        s"(${quote(shape.name)}, ${list(fields)})"
      list(rows)

    val types = plan.rules.flatMap(r =>
      r.tests.collect {
        case Test(_, _, Atom.Member(kind, _)) => r.at -> names.typeName(kind)
      }
    ).toMap
    val blocks = input.blocks.map: block =>
      val ordinary = block.handlers.map(h => h.input.name.at -> statement(h))
      val groups   = block.decisions.map(d => d.input.name.at -> group(d, input.fallback, types))
      val rules = (ordinary ++ groups).sortBy((at, _) => (at.line, at.column)).map((_, statement) =>
        statement
      )
      val states = list((block.state :: block.peers).map(pattern))
      s"($states, ${list(rules)})"
    val fixed =
      list(input.fixed.map(field => s"(${quote(field.name.text)}, ${quote(field.kind.text)})"))
    val theory   = "Vow_" + name
    val snapshot = ScalaTarget.Module(theory + ".vowsrc", text)
    val source = raw"""theory $theory
      |  imports Frontend
      |begin
      |
      |definition source_sha256 :: string where "source_sha256 = ''${plan.digest}''"
      |definition states :: shapes where "states = ${layout(plan.schema.states)}"
      |definition events :: shapes where "events = ${layout(plan.schema.inputs)}"
      |definition sinks :: shapes where "sinks = ${layout(plan.schema.requests)}"
      |definition policies :: "local_policy list" where "policies = ${policyDefinitions(
                       input,
                       plan,
                       names
                     )}"
      |definition fixed_fields :: "(string \<times> string) list" where "fixed_fields = $fixed"
      |definition parsed :: source_program where
      |  "parsed = (${statement(input.start)},
      |    ${blocks.mkString("[", ",\n     ", "]")}, ${quote(input.fallback.text)})"
      |
      |definition rules :: "handler list" where "rules = resolve_rules states events sinks parsed"
      |
      |external_file "${snapshot.filename}"
      |local_setup \<open>read_process "${snapshot.filename}"\<close>
      |external_file "${module.filename}"
      |local_setup \<open>read_decision "${module.filename}"\<close>
      |
      |theorem source_schema:
      |  "state_declaration fixed_fields states state_words \<and>
      |   channel_declaration imported_names events event_words \<and>
      |   channel_declaration imported_names sinks request_words"
      |  by (unfold state_words_def event_words_def request_words_def imported_names_def, code_simp)
      |
      |theorem public_schema:
      |  "constructors ''State'' states @ constructors ''Event'' events @
      |   constructors ''Request'' sinks = emitted_schema"
      |  by (unfold emitted_schema_def, code_simp)
      |
      |theorem policy_translation:
      |  "concat (map declaration_tokens policies) = policy_words \<and>
      |   concat (map render_policy policies) = emitted_policies \<and>
      |   concat (map (\<lambda>(x,t). [''fixed'', x, '':'', t]) fixed_fields) = fixed_words"
      |  by (unfold policy_words_def emitted_policies_def fixed_words_def, code_simp)
      |
      |lemma source_tokens: "program_tokens parsed = source_words"
      |  by (unfold source_words_def, code_simp)
      |
      |lemma emitted_method: "render_decision (lower rules) (snd (snd parsed)) = emitted"
      |  by (unfold rules_def emitted_def, code_simp)
      |
      |theorem certified: "source_correct source_words states events sinks emitted"
      |  by (rule translation[OF source_tokens emitted_method[unfolded rules_def]])
      |
      |end
      |""".stripMargin
    List(
      snapshot,
      ScalaTarget.Module(theory + ".thy", source),
      NativeDispatch.assembly(plan, name),
      NativeDispatch.certificate(name, plan)
    ) ++ expectations(theory, plan)
