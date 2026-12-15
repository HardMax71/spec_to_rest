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

  private def pattern(p: Source.Pattern, binding: Boolean): String =
    val fields = p.entries.map: (field, value) =>
      val body = p.expressions.get(field.text) match
        case Some(Source.Expression.Calculate(a, op, b)) =>
          s"Some (Arithmetic ${operand(a)} ${quote(op.text)} ${operand(b)})"
        case Some(Source.Expression.Select(t, a, b)) =>
          s"Some (Conditional ${test(t)} ${operand(a)} ${operand(b)})"
        case None if field.at == value.at => "None"
        case None if binding              => s"Some ${quote(value.text)}"
        case None                         => s"Some (Value ${operand(value)})"
      s"(${quote(field.text)}, $body)"
    s"(${quote(p.name.text)}, ${list(fields)})"

  private def action(a: Source.Action): String =
    a match
      case Source.Action.Reject(reason) => s"(Deny ${quote(reason.text)})"
      case Source.Action.Move(state, requests) =>
        s"(Move ${pattern(state, false)} ${list(requests.map(pattern(_, false)))})"

  private def statement(h: Source.Handler): String =
    val other  = h.alternative.fold("None")(a => s"(Some ${action(a)})")
    val guards = list(h.tests.map(test))
    s"Rule ${flag(h.expectation)} ${pattern(h.input, true)} $guards ${action(h.result)} $other"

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

    val blocks = input.blocks.map: block =>
      val rules = block.handlers.map(statement).mkString("[", ",\n        ", "]")
      s"(${pattern(block.state, true)}, $rules)"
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
      |definition parsed :: source_program where
      |  "parsed = (${statement(input.start)},
      |    ${blocks.mkString("[", ",\n     ", "]")}, ${quote(input.fallback.text)})"
      |
      |external_file "${snapshot.filename}"
      |local_setup \<open>read_process "${snapshot.filename}"\<close>
      |external_file "${module.filename}"
      |local_setup \<open>read_decision "${module.filename}"\<close>
      |
      |theorem certified: "source_correct source_words states events sinks emitted"
      |  by (rule translation[where p=parsed], unfold source_words_def emitted_def, code_simp, code_simp)
      |
      |end
      |""".stripMargin
    List(
      snapshot,
      ScalaTarget.Module(theory + ".thy", source),
      NativeDispatch.assembly(plan, name),
      NativeDispatch.certificate(name, plan)
    )
