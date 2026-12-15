package vow

object ScalaTarget:
  final case class Module(filename: String, source: String)

  final case class Generated(code: Module, checks: Module):
    def files: List[Module] =
      List(code, checks)

  def build(
      checked: Verify.Checked,
      budget: Int,
      selector: Boolean = false
  ): Either[List[Problem], Generated] =
    for
      checks <- ScalaChecks.emit(checked, budget)
      code   <- emit(checked, experimental = false, selector)
    yield Generated(code, checks)

  def emit(
      checked: Verify.Checked,
      experimental: Boolean,
      selector: Boolean = false
  ): Either[List[Problem], Module] =
    if !experimental && !checked.proved then Left(checked.unresolved)
    else
      val plan   = checked.plan
      val name   = plan.process + (if experimental then "ExperimentalDecision" else "Decision")
      val source = new Renderer(plan, name).module(checked, experimental, selector)
      Right(Module(name + ".scala", source))

  private[vow] def declarations(plan: Plan, name: String): List[String] =
    val renderer = new Renderer(plan, name)
    if plan.journal.isDefined then renderer.body else renderer.declarations

  private val reservedFields =
    """abstract case catch class def do else enum export extends false final finally for forSome
      |given if implicit import lazy macro match new null object override package private protected
      |return sealed super then this throw trait true try type using val var while with yield
      |asInstanceOf canEqual clone copy eq equals finalize getClass hashCode isInstanceOf ne
      |notify notifyAll ordinal productArity productElement productElementName productElementNames
      |productIterator productPrefix synchronized toString wait""".stripMargin.split("\\s+").toSet

  private[vow] def fieldName(field: Field): String =
    if reservedFields(field.name) then s"f_${field.name}" else field.name

  private[vow] def tag(shape: Shape): String =
    shape.name.replace('.', '_')

  final private[vow] class Names(plan: Plan, name: String):
    private val schema = plan.schema
    private val reservedTypes = Set(
      "State",
      "Event",
      "Request",
      "Decision",
      "CanEqual",
      "Option",
      "Some",
      "None",
      "List",
      "Nil",
      "String",
      name
    ) ++ schema.states.map(_.name) ++ plan.projections.map(_.terms.name) ++
      Option.when(plan.commitments.nonEmpty)("Commitment") ++
      Option.when(plan.journal.isDefined)(Set(
        "JournalRules",
        "Post",
        "Entry",
        "Command",
        "Input",
        "Accepted",
        "Book",
        "Authority",
        "Journal",
        "Long",
        "Left",
        "Right",
        "Either",
        "Map",
        "Vector",
        "Iterable",
        "Boolean",
        "Int"
      )).toList.flatten

    def itemName(kind: String): String =
      "Item_" + typeName(kind)

    def items(kind: String, names: Vector[String], prefix: String): String =
      val item   = prefix + itemName(kind)
      val values = names.map(name => item + "." + name)
      schema.domains(kind) match
        case Domain.Series(_, _, true) => values.headOption.fold("None")(name => s"Some($name)")
        case _                         => values.mkString(s"List[$item](", ", ", ")")

    def expression(a: Atom, slots: Vector[String], prefix: String = ""): String =
      def read(arg: Atom): String =
        expression(arg, slots, prefix)
      a match
        case Atom.Slot(i)              => slots(i)
        case Atom.Number(n)            => n.toString
        case Atom.Member(kind, member) => s"$prefix${typeName(kind)}.$member"
        case Atom.Items(kind, values)  => items(kind, values, prefix)
        case Atom.Calculate(_, left, op, right, _, _) =>
          s"(${read(left)}.toLong $op ${read(right)}).toInt"
        case Atom.Select(test, yes, no) =>
          s"(if ${condition(test, slots, prefix)} then ${read(yes)} else ${read(no)})"

    def condition(test: Test, slots: Vector[String], prefix: String): String =
      s"${expression(test.left, slots, prefix)} ${test.op.symbol} ${expression(test.right, slots, prefix)}"

    def typeName(kind: String): String =
      val local = schema.aliases.getOrElse(
        kind,
        if kind.contains('.') then "Imported_" + kind.replace('.', '_') else kind
      )
      if reservedTypes(local) then s"T_$local" else local

  final private[vow] class Renderer(plan: Plan, name: String):
    private val schema   = plan.schema
    private val handlers = plan.rules.filterNot(_.expectation)
    private val names    = new Names(plan, name)

    private lazy val clauses = handlers.flatMap(branches)

    def module(checked: Verify.Checked, experimental: Boolean, selector: Boolean): String =
      val status  = if experimental then "EXPERIMENTAL" else "CHECKED"
      val pending = checked.unresolved.map(p => s"// ${p.code} line ${p.at.line}: ${p.message}")
      val lines = List(
        s"package vow.generated.${plan.module.text}",
        "",
        s"object $name:",
        s"  val verification: String = \"$status\"",
        s"  val version: Int = ${plan.version}",
        s"  val sourceHash: String = \"${plan.digest}\""
      ) ++ body ++ (if selector then NativeDispatch.bridge(clauses, plan.fallback) else Nil)
      (List(s"// $status - generated by vow, edition 1") ++ pending ++ lines).mkString(
        "",
        "\n",
        "\n"
      )

    def body: List[String] =
      declarations ++ List(
        "",
        "  enum Decision derives CanEqual:",
        "    case Commit(next: State, requests: List[Request])",
        "    case Reject(reason: String)",
        "",
        "  def decide(previous: Option[State], input: Event): Decision =",
        "    (previous, input) match"
      ) ++ clauses.map(_.direct) ++ List(
        s"""      case _ => Decision.Reject("${plan.fallback}")"""
      ) ++ plan.journal.toList.flatMap(ScalaJournal.emit(_, names))

    def declarations: List[String] =
      domains ++ constructors("State", schema.states) ++ constructors("Event", schema.inputs) ++
        constructors("Request", schema.requests) ++ commitments

    private def commitments: List[String] =
      if plan.commitments.isEmpty then Nil
      else
        val cases = schema.states.map: state =>
          val open = plan.projections.flatMap: duty =>
            duty.pending.get(state).map: indices =>
              val fields = indices.map(i => s"saved.${fieldName(state.fields(i))}")
              "Commitment." + call(duty.terms, fields)
          val variant = s"State.${tag(state)}"
          if state.fields.isEmpty then s"      case $variant => Nil"
          else if open.isEmpty then s"      case _: $variant => Nil"
          else s"      case saved: $variant => " + open.mkString("List(", ", ", ")")
        constructors("Commitment", plan.projections.map(_.terms)) ++ List(
          "",
          "  def pending(state: State): List[Commitment] =",
          "    state match"
        ) ++ cases

    private def domains: List[String] =
      val declarations = schema.domains.toList.sortBy(_._1).flatMap: (kind, shape) =>
        val t = names.typeName(kind)
        def opaque(base: String, constructor: String): List[String] =
          List(
            "",
            s"  opaque type $t <: $base = $base",
            s"  val $t: $base => Option[$t] = $constructor"
          )
        shape match
          case Domain.Instant             => opaque("scala.Long", "value => Option.when(value >= 0L)(value)")
          case Domain.Key                 => opaque("String", "value => Option(value).filter(_.nonEmpty)")
          case Domain.Range(low, high, _) => opaque("Int", s"bounded($low, $high)")
          case Domain.Series(members, limit, opt) =>
            val item = names.itemName(kind)
            val base = if opt then s"Option[$item]" else s"List[$item]"
            val create = if opt then "value => Some(value)"
            else s"value => Option.when(value.size <= $limit)(value)"
            List(
              "",
              s"  enum $item derives CanEqual:",
              "    case " + members.mkString(", ")
            ) ++ opaque(base, create)
          case Domain.Choice(members) =>
            List("", s"  enum $t derives CanEqual:", "    case " + members.mkString(", "))
      val needsBounds = schema.domains.values.exists:
        case Domain.Range(_, _, _) => true
        case _                     => false
      if !needsBounds then declarations
      else
        declarations ++ List(
          "",
          "  private def bounded(low: Int, high: Int)(value: Int): Option[Int] =",
          "    Option.when(low <= value && value <= high)(value)"
        )

    private def call(shape: Shape, fields: Vector[String]): String =
      tag(shape) + (if fields.isEmpty then "" else fields.mkString("(", ", ", ")"))

    private def constructors(group: String, variants: List[Shape]): List[String] =
      if variants.isEmpty then List("", s"  sealed trait $group derives CanEqual")
      else
        List("", s"  enum $group derives CanEqual:") ++ variants.map: variant =>
          val fields = variant.fields.map(f => s"${fieldName(f)}: ${names.typeName(f.kind)}")
          "    case " + call(variant, fields)

    private def branches(rule: Rule): List[NativeDispatch.Branch] =
      val route      = rule.route
      val savedCount = route.state.fold(0)(_.fields.size)
      val slots = route.fields.zipWithIndex.map: (field, i) =>
        val owner = if i < savedCount then "saved" else "event"
        s"$owner.${fieldName(field)}"

      def select(owner: String, group: String, shape: Shape): String =
        val variant = s"$group.${tag(shape)}"
        if shape.fields.isEmpty then variant else s"$owner: $variant"

      val before  = route.state.fold("None")(s => s"Some(${select("saved", "State", s)})")
      val event   = select("event", "Event", route.input)
      val pattern = s"$before, $event"

      def make(c: Construct): String =
        call(c.shape, c.args.map(names.expression(_, slots)))

      def answer(a: Action): String =
        a match
          case Action.Reject(code) => s"""Decision.Reject("$code")"""
          case Action.Move(state, requests) =>
            val effects = if requests.isEmpty then "Nil"
            else requests.map(c => "Request." + make(c)).mkString("List(", ", ", ")")
            s"Decision.Commit(State.${make(state)}, $effects)"

      val tests = rule.tests.map(t => names.condition(t, slots, ""))
      NativeDispatch.Branch(pattern, tests, answer(rule.result)) ::
        rule.alternative.toList.map(a => NativeDispatch.Branch(pattern, Nil, answer(a)))
