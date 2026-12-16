package vow

import vow.isabelle.DecisionCore as Core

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
      val plan     = checked.plan
      val name     = plan.process + (if experimental then "ExperimentalDecision" else "Decision")
      val renderer = new Renderer(plan, name)
      Either.cond(
        !selector || renderer.claimsProved,
        Module(name + ".scala", renderer.module(checked, experimental, selector)),
        List(plan.module.error(
          "V215",
          "The proof checker could not establish every inline expectation.",
          "The decision checks passed. Compare the expressions in each expectation with its handler. No proof files were written."
        ))
      )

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

  private val reservedBindings = reservedFields ++
    """state input move model pending finished handle decide allows usage complete deliver
      |forbidden bounded scala""".stripMargin.split("\\s+")

  private[vow] def binding(name: String): String =
    if reservedBindings(name) then "v_" + name else name

  private[vow] def tag(shape: Shape): String =
    shape.name.replace('.', '_')

  private[vow] def memberName(name: String): String =
    val field = name.head.toLower.toString + name.tail
    if reservedFields(field) then "participant" + name else field

  private[vow] def domains(entries: List[(String, Domain)]): List[String] =
    val declarations = entries.flatMap: (t, shape) =>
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
          val item = "Item_" + t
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
    val needsBounds = entries.exists:
      case (_, Domain.Range(_, _, _)) => true
      case _                          => false
    if !needsBounds then declarations
    else
      declarations ++ List(
        "",
        "  private def bounded(low: Int, high: Int)(value: Int): Option[Int] =",
        "    Option.when(low <= value && value <= high)(value)"
      )

  private[vow] val commonTypes =
    "State Event Request Decision CanEqual Option Some None List Nil String".split(' ').toSet

  private[vow] val journalTypes =
    """JournalRules Post Entry Command Input Accepted Book Authority Journal
      |Long Left Right Either Map Vector Iterable Boolean Int""".stripMargin.split("\\s+").toSet

  final private[vow] class Names(plan: Plan, name: String, shared: Map[String, String] = Map.empty):
    private val schema = plan.schema
    private val reservedTypes = commonTypes ++ Set(name) ++ schema.states.map(_.name) ++
      plan.projections.map(_.terms.name) ++ Option.when(plan.commitments.nonEmpty)("Commitment") ++
      (if plan.journal.isDefined then journalTypes else Set.empty[String])

    def itemName(kind: String): String =
      "Item_" + typeName(kind)

    def items(kind: String, names: Vector[String], prefix: String): String =
      val item   = prefix + itemName(kind)
      val values = names.map(name => item + "." + name)
      schema.domains(kind) match
        case Domain.Series(_, _, true) => values.headOption.fold("None")(name => s"Some($name)")
        case _ if shared.nonEmpty      => FlowNames.call(s"List[$item]", values)
        case _                         => values.mkString(s"List[$item](", ", ", ")")

    def expression(a: Atom, slots: Int => String, prefix: String = ""): String =
      def read(arg: Atom): String =
        expression(arg, slots, prefix)
      a match
        case Atom.Call(policy, indices) =>
          policyName(policy) + indices.map(slots).mkString("(", ", ", ")")
        case Atom.Slot(i)              => slots(i)
        case Atom.Number(n)            => n.toString
        case Atom.Member(kind, member) => s"$prefix${typeName(kind)}.$member"
        case Atom.Items(kind, values)  => items(kind, values, prefix)
        case Atom.Calculate(_, left, op, right, _, _) =>
          s"(${read(left)}.toLong ${op.symbol} ${read(right)}).toInt"
        case Atom.Select(test, yes, no) =>
          s"(if ${condition(test, slots, prefix)} then ${read(yes)} else ${read(no)})"

    def condition(test: Test, slots: Int => String, prefix: String): String =
      s"${expression(test.left, slots, prefix)} ${test.op.symbol} ${expression(test.right, slots, prefix)}"

    private def policyName(p: Policy): String =
      if shared.isEmpty then s"policy_${p.name}" else s"policy_${name}_${p.name}"

    def policies(handlers: List[Rule]): List[String] =
      val used = handlers.flatMap(_.tests.collect {
        case Test(Atom.Call(p, _), _, _) => p
      }).distinct
      plan.policies.filter(used.contains).flatMap: policy =>
        DecisionSource.policy(policy, policyName(policy).stripPrefix("policy_"), this)

    def typeName(kind: String): String =
      val local = schema.aliases.getOrElse(
        kind,
        if kind.contains('.') then "Imported_" + kind.replace('.', '_') else kind
      )
      shared.getOrElse(kind, if reservedTypes(local) then s"T_$local" else local)

  final private[vow] class Renderer(
      plan: Plan,
      name: String,
      shared: Map[String, String] = Map.empty,
      variantName: Shape => String = tag
  ):
    private val schema   = plan.schema
    private val handlers = plan.rules.filterNot(_.expectation)
    private val names    = new Names(plan, name, shared)

    private lazy val source = new DecisionSource(plan, names)

    def claimsProved: Boolean =
      source.claimsProved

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
      ) ++ body ++ (if selector then source.bridge else Nil)
      (List(s"// $status - generated by vow, edition 1") ++ pending ++ lines).mkString(
        "",
        "\n",
        "\n"
      )

    def body: List[String] =
      declarations ++ names.policies(handlers) ++ List(
        "",
        "  enum Decision derives CanEqual:",
        "    case Commit(next: State, requests: List[Request])",
        "    case Reject(reason: String)",
        ""
      ) ++ (if shared.isEmpty then source.decision else sharedDecision) ++
        plan.journal.toList.flatMap(ScalaJournal.emit(_, names))

    private def sharedDecision: List[String] =
      List(
        "  def decide(previous: Option[State], input: Event): Decision =",
        "    (previous, input) match"
      ) ++ plan.compiled.map:
        case Core.Branch(route, conditions, selection) =>
          sharedBranch(route, conditions, selection.action)
      .appended(s"""      case _ => Decision.Reject("${plan.fallback}")""")

    def declarations: List[String] =
      val types = if shared.nonEmpty then Nil
      else
        domains(schema.orderedDomains.map((kind, domain) =>
          names.typeName(kind) -> domain
        ))
      types ++ constructors("State", schema.states) ++ constructors("Event", schema.inputs) ++
        constructors("Request", schema.requests) ++ commitments

    private def commitments: List[String] =
      if plan.commitments.isEmpty then Nil
      else
        val cases = schema.states.map: state =>
          val open = plan.projections.flatMap: duty =>
            duty.pending.get(state).map: indices =>
              val fields = indices.map(i => s"saved.${fieldName(state.fields(i))}")
              "Commitment." + call(duty.terms, fields)
          val variant = s"State.${variantName(state)}"
          if state.fields.isEmpty then s"      case $variant => Nil"
          else if open.isEmpty then s"      case _: $variant => Nil"
          else s"      case saved: $variant => " + open.mkString("List(", ", ", ")")
        constructors("Commitment", plan.projections.map(_.terms)) ++ List(
          "",
          "  def pending(state: State): List[Commitment] =",
          "    state match"
        ) ++ cases

    private def call(shape: Shape, fields: Vector[String]): String =
      variantName(shape) + (if fields.isEmpty then "" else fields.mkString("(", ", ", ")"))

    private def constructors(group: String, variants: List[Shape]): List[String] =
      source.constructors(group, variants, variantName)

    private def sharedBranch(
        route: Route,
        conditions: List[DecisionCompiler.Condition],
        action: Action
    ): String =
      val savedCount = route.state.fold(0)(_.fields.size)
      val slots = route.fields.zipWithIndex.map: (field, i) =>
        val owner = if i < savedCount then "saved" else "event"
        s"$owner.${fieldName(field)}"

      def select(owner: String, group: String, shape: Shape): String =
        val variant = s"$group.${variantName(shape)}"
        if shape.fields.isEmpty then variant else s"$owner: $variant"

      val before = route.state.fold("None")(s => s"Some(${select("saved", "State", s)})")
      val event  = select("event", "Event", route.input)
      branch(conditions, action, names, slots, _ => s"$before, $event"): (action, make) =>
        action match
          case Action.Reject(code) => s"""Decision.Reject("$code")"""
          case Action.Move(state, requests) =>
            val effects = if requests.isEmpty then "Nil"
            else requests.map(c => "Request." + call(c.shape, make(c))).mkString("List(", ", ", ")")
            val next = "State." + call(state.shape, make(state))
            FlowNames.call("Decision.Commit", List(next, effects))

  private[vow] def branch(
      conditions: List[DecisionCompiler.Condition],
      action: Action,
      names: Names,
      slots: Vector[String],
      pattern: Vector[String] => String
  )(answer: (Action, Construct => Vector[String]) => String): String =
    val used = scala.collection.mutable.BitSet.empty
    def read(index: Int): String =
      val _ = used.add(index)
      slots(index)
    def make(c: Construct): Vector[String] =
      c.args.map(names.expression(_, read))
    def predicate(test: Test): String =
      names.condition(test, read, "")
    val tests = conditions.map:
      case Core.Guard(test)   => predicate(test)
      case Core.Unless(group) => group.map(predicate).mkString("!(", " && ", ")")
    val guard =
      if tests.isEmpty then "" else tests.mkString("\n          if ", " &&\n             ", "")
    val result   = answer(action, make)
    val bindings = slots.indices.toVector.map(i => if used(i) then slots(i) else "_")
    s"      case (${pattern(bindings)})$guard =>\n" + result.linesIterator.map("        " + _)
      .mkString("\n")
