package vow

private[vow] object Symbolic:
  enum Purpose derives CanEqual:
    case Check
    case Difference(next: Plan)
    case Upgrade(mapping: Migration)
    case Review(mapping: Migration)

  private def pairs(terms: List[Atom], ordered: Boolean): List[Test] =
    terms.distinct.tails.flatMap:
      case first :: rest =>
        rest.flatMap: other =>
          val same = Test(first, Comparison.Eq, other)
          if ordered then List(same, Test(first, Comparison.Lt, other)) else List(same)
      case Nil => Nil
    .toList

  def equalities(outputs: List[Construct]): List[Test] =
    outputs.groupBy(_.shape).toList.sortBy((shape, _) => (shape.owner, shape.name)).flatMap:
      (_, group) =>
        group.map(_.args).transpose.flatMap(column => pairs(column.toList, ordered = false))
    .toList

  // Every observation used by Verify.inspect must be constant within a solver class.
  // For commitments, both sides of a comparison can be projections of the saved state,
  // the event or the next state. No request arguments participate in those checks.
  private def relationships(
      plan: Plan,
      route: Route,
      rules: List[Rule],
      comparing: Boolean
  ): List[Test] =
    val outcomes = rules.flatMap(Examples.outputs)
    val claims   = if comparing || rules.exists(_.expectation) then equalities(outcomes) else Nil
    val duties = if comparing || plan.commitments.isEmpty then Nil
    else
      val inputs = route.fields.zipWithIndex.map((field, index) => field -> Atom.Slot(index))
      val saved = outcomes.filter(output => plan.schema.states.contains(output.shape)).flatMap:
        state => state.shape.fields.zip(state.args)
      val bindings                         = (inputs ++ saved).groupMap((field, _) => field)((_, term) => term)
      def values(field: Field): List[Atom] = bindings.getOrElse(field, Vector.empty).toList
      plan.commitments.flatMap: duty =>
        // Stored terms and receipts use the same named fields. Only balances
        // and clocks can compare distinct roles or depend on ordering.
        val terms = duty.terms.fields.toList.flatMap(field => pairs(values(field), ordered = false))
        val progress = duty.lifecycle.progress.toList.flatMap: part =>
          pairs(values(part.total) ++ values(part.remaining), ordered = true)
        val time = duty.deadline.toList.flatMap: deadline =>
          val instants = List(deadline.due, deadline.reading, deadline.stamp).flatMap(values)
          pairs(instants, ordered = true)
        terms ++ progress ++ time
    claims ++ duties

  final case class Observations(
      guards: List[DecisionCompiler.Guard],
      tests: List[Test],
      calculations: List[Atom.Calculate]
  )

  def observe(plan: Plan, route: Route, purpose: Purpose = Purpose.Check): Observations =
    purpose match
      case Purpose.Check            => decision(plan, route, None)
      case Purpose.Difference(next) => decision(plan, route, Some(next))
      case Purpose.Upgrade(mapping) => SymbolicMigration.observations(mapping, route)
      case Purpose.Review(mapping) =>
        val probes = decision(plan, route, None)
        val newValues = route.fields.zipWithIndex.toList.flatMap: (field, index) =>
          val kind = field.kind
          (mapping.old.schema.domains.get(kind), plan.schema.domains(kind)) match
            case (Some(Domain.Choice(old)), Domain.Choice(members)) =>
              members.diff(old).map(name =>
                Test(Atom.Slot(index), Comparison.Eq, Atom.Member(kind, name))
              )
            case _ => Nil
        val paths = if newValues.isEmpty then Nil
        else
          plan.rulesFor(route).flatMap(_.tests).flatMap:
            case Test(Atom.Call(policy, slots), _, _) => policy.pathTests(slots)
            case _                                    => Nil
        probes.copy(tests = (probes.tests ++ newValues ++ paths).distinct)

  private def decision(plan: Plan, route: Route, next: Option[Plan]): Observations =
    val rules        = plan.rulesFor(route) ++ next.toList.flatMap(_.rulesFor(route))
    val results      = rules.flatMap(Examples.outputs).flatMap(_.args)
    val guards       = DecisionCompiler.probes(rules)
    val conditions   = results.collect { case Atom.Select(test, _, _) => test }
    val relations    = relationships(plan, route, rules, next.nonEmpty)
    val calculations = results.collect { case calc: Atom.Calculate => calc }
    Observations(guards, (conditions ++ relations).distinct, calculations.distinct)
