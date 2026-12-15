package vow

private[vow] object DecisionProof:
  private def quote(value: String): String =
    s"''$value''"

  private def list(values: Iterable[String]): String =
    values.mkString("[", ", ", "]")

  private def flag(value: Boolean): String =
    if value then "True" else "False"

  def apply(plan: Plan, module: ScalaTarget.Module): ScalaTarget.Module =
    val name  = module.filename.stripSuffix(".scala")
    val names = new ScalaTarget.Names(plan, name)

    def encode(rule: Rule): String =
      val route = rule.route
      val saved = route.state.fold(0)(_.fields.size)
      def variant(shape: Shape): String =
        s"(${quote(ScalaTarget.tag(shape))}, ${flag(shape.fields.nonEmpty)})"
      def atom(value: Atom): String =
        value match
          case Atom.Slot(i) =>
            val field = ScalaTarget.fieldName(route.fields(i))
            s"(Ref ${flag(i < saved)} ${quote(field)})"
          case Atom.Number(n)       => s"(Numeric ${quote(n.toString)})"
          case Atom.Member(kind, m) => s"(Member ${quote(names.typeName(kind))} ${quote(m)})"
          case Atom.Items(kind, entries) =>
            val optional = plan.schema.domains(kind) match
              case Domain.Series(_, _, opt) => opt
              case _                        => false
            s"(Items ${quote(names.itemName(kind))} ${flag(optional)} ${list(entries.map(quote))})"
          case Atom.Calculate(_, a, op, b, _, _) =>
            s"(Calculate ${atom(a)} ${quote(op)} ${atom(b)})"
          case Atom.Select(t, a, b) =>
            s"(Choose ${atom(t.left)} ${quote(t.op.symbol)} ${atom(t.right)} ${atom(a)} ${atom(b)})"

      def make(c: Construct): String =
        s"(${quote(ScalaTarget.tag(c.shape))}, ${list(c.args.map(atom))})"
      def result(action: Action): String =
        action match
          case Action.Reject(code) => s"(Reject ${quote(code)})"
          case Action.Move(s, rs)  => s"(Commit ${make(s)} ${list(rs.map(make))})"

      if rule.expectation then "Expect"
      else
        val state   = route.state.fold("None")(s => "Some " + variant(s))
        val pattern = s"($state, ${variant(route.input)})"
        val tests =
          rule.tests.map(t => s"(${atom(t.left)}, ${quote(t.op.symbol)}, ${atom(t.right)})")
        val alt = rule.alternative.fold("None")(a => "(Some " + result(a) + ")")
        s"Handle $pattern ${list(tests)} ${result(rule.result)} $alt"

    val rules  = plan.rules.map(encode).mkString("[", ",\n     ", "]")
    val theory = "Vow_" + name
    val source = raw"""theory $theory
      |  imports Decision
      |begin
      |
      |definition source_sha256 :: string where "source_sha256 = ''${plan.digest}''"
      |definition handlers :: "handler list" where
      |  "handlers =
      |    $rules"
      |external_file "${module.filename}"
      |local_setup \<open>read_decision "${module.filename}"\<close>
      |
      |theorem certified: "implements emitted handlers ${quote(plan.fallback)}"
      |  by (rule decision_correct, simp add: handlers_def emitted_def render_decision_def)
      |
      |end
      |""".stripMargin
    ScalaTarget.Module(theory + ".thy", source)
