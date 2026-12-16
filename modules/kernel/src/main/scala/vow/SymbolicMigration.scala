package vow

private[vow] object SymbolicMigration:
  // Express both versions over the old input variables. The left side migrates
  // a decision's outputs, the right side consumes a migrated state and event.
  def observations(mapping: Migration, route: Route): Symbolic.Observations =
    val prior     = mapping.old.rulesFor(route)
    val saved     = route.state.map(mapping.states)
    val input     = mapping.inputs(route.input)
    val offset    = route.state.fold(0)(_.fields.size)
    val fields    = Vector.tabulate(route.input.fields.size)(i => Atom.Slot(i + offset))
    val target    = Route(saved.map(_.shape), input.shape)
    val arguments = saved.toVector.flatMap(_.args) ++ input.args.map(substitute(_, fields))
    val current   = mapping.next.rulesFor(target)

    def convert(output: Construct, table: Map[Shape, Construct]): Construct =
      val template = table(output.shape)
      Construct(template.shape, template.args.map(substitute(_, output.args)))

    val expected = prior.flatMap: rule =>
      (rule.result :: rule.alternative.toList).flatMap:
        case Action.Reject(_) => Nil
        case Action.Move(next, requests) =>
          convert(next, mapping.states) :: requests.map(convert(_, mapping.requests))
    val actual = current.flatMap(Examples.outputs).map: output =>
      Construct(output.shape, output.args.map(substitute(_, arguments)))
    val guards =
      DecisionCompiler.probes(prior) ++ DecisionCompiler.probes(current).map(_.rewrite(test =>
        rewrite(test, arguments)
      ))
    Symbolic.Observations(guards.distinct, Symbolic.equalities(expected ++ actual).distinct, Nil)

  private def rewrite(test: Test, fields: Vector[Atom]): Test =
    Test(substitute(test.left, fields), test.op, substitute(test.right, fields))

  private def substitute(value: Atom, fields: Vector[Atom]): Atom =
    def replace(atom: Atom): Atom =
      substitute(atom, fields)
    value match
      case Atom.Slot(index) => fields(index)
      case Atom.Calculate(kind, a, op, b, low, high) =>
        Atom.Calculate(kind, replace(a), op, replace(b), low, high)
      case Atom.Select(test, yes, no) =>
        Atom.Select(rewrite(test, fields), replace(yes), replace(no))
      case Atom.Call(policy, slots) => policy.expression(slots.map(fields))
      case literal                  => literal
