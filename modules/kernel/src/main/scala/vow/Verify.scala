package vow

object Verify:
  val DefaultBudget = 200000

  final class Checked private[Verify] (
      val plan: Plan,
      val examined: Int,
      val unresolved: List[Problem],
      private[vow] val runs: List[Scenario.Run],
      private[vow] val journals: List[Ledger.Run]
  ):
    def proved: Boolean =
      unresolved.isEmpty

  final private case class Progress(
      count: Int = 0,
      errors: List[Problem] = Nil,
      pending: List[Problem] = Nil
  )

  def apply(plan: Plan, budget: Int = DefaultBudget): Either[List[Problem], Checked] =
    val pivots = Examples.pivots(plan)
    val exact  = Examples.calculated(plan)
    val seen   = plan.rules.filterNot(_.expectation).map(_.route.input.name).toSet
    val unused = plan.schema.inputs.filterNot(s => seen.contains(s.name)).map: shape =>
      plan.sources(shape.name).error(
        "V201",
        s"No handler for ${shape.name}.",
        "Handle the event explicitly, even if it should always be refused."
      )
    val groups = plan.activeRoutes.toList.sortBy(_.label).map(r => r -> plan.rulesFor(r))
    val report = groups.foldLeft(Progress(errors = unused)) { case (acc, (route, rules)) =>
      val space = new Examples.Space(route, plan.schema, pivots, exact)
      if space.size > budget - acc.count then
        val at = rules.headOption.fold(plan.module.at)(_.at)
        val issue = Problem(
          "V202",
          at,
          s"Unresolved: ${route.label} needs ${space.size} representative inputs.",
          s"Set --budget to at least ${acc.count + space.size} for this route or simplify the fields."
        )
        if route.fields.exists(f => exact(f.kind)) then
          acc.copy(errors =
            issue.copy(hint = "Cannot prove arithmetic bounds. " + issue.hint) :: acc.errors
          )
        else if rules.count(!_.expectation) > 1 then
          acc.copy(
            errors = issue.copy(hint =
              "Cannot establish that handlers are disjoint. " + issue.hint
            ) :: acc.errors
          )
        else acc.copy(pending = issue :: acc.pending)
      else
        val failures = inspect(plan, rules, space)
        acc.copy(count = acc.count + space.size.toInt, errors = failures ::: acc.errors)
    }
    if report.errors.nonEmpty then Left(report.errors.reverse ++ report.pending.reverse)
    else
      Scenario.verify(plan, plan.scenarios, plan.histories, budget).map: (runs, journals) =>
        new Checked(plan, report.count, report.pending.reverse, runs, journals)

  private def inspect(plan: Plan, rules: List[Rule], space: Examples.Space): List[Problem] =
    val (claims, handlers) = rules.partition(_.expectation)
    val reached            = scala.collection.mutable.Set.empty[(Position, Boolean)]
    val failures           = scala.collection.mutable.LinkedHashMap.empty[Position, Problem]
    space.cells.foreach: cell =>
      rules.foreach: r =>
        val _ = reached.add(r.at -> cell.matches(r))
      rules.foreach: r =>
        cell.choose(r).foreach:
          case Action.Move(state, effects) =>
            (state :: effects).foreach: output =>
              output.args.foreach:
                case calc: Atom.Calculate => calc.read(cell.values) match
                    case Scalar.Invalid(reason) =>
                      val _ = failures.getOrElseUpdate(
                        r.at,
                        Problem(
                          "V211",
                          r.at,
                          s"Unsafe calculation on ${cell.render(plan.schema)}.",
                          reason
                        )
                      )
                    case _ => ()
                case _ => ()
          case _ => ()
      val selected = handlers.flatMap(r => cell.choose(r).map(r -> _))
      selected match
        case (first, _) :: (second, _) :: _ =>
          val _ = failures.getOrElseUpdate(
            second.at,
            Problem(
              "V203",
              second.at,
              s"Overlapping handlers. The other handler is on line ${first.at.line}.",
              s"Both match ${cell.render(plan.schema)}. Make the guards disjoint."
            )
          )
        case _ =>
          val actual = selected.headOption.fold[Action](Action.Reject(plan.fallback))(_._2)
          if plan.commitments.nonEmpty then
            val result = cell.outcome(actual)
            plan.commitments.foreach: duty =>
              duty.violation(cell, result, plan.schema).foreach: message =>
                val at = selected.headOption.fold(plan.fallbackAt)(_._1.at)
                val _ = failures.getOrElseUpdate(
                  duty.name.at,
                  Problem(
                    "V210",
                    at,
                    s"Commitment ${duty.name.text} failed for ${cell.render(plan.schema)}.",
                    s"$message Got ${result.render(plan.schema)}. Declared on line ${duty.name.at.line}."
                  )
                )
          claims.foreach: claim =>
            cell.choose(claim).foreach: required =>
              val observed = cell.outcome(actual)
              val expected = cell.outcome(required)
              if observed != expected then
                val _ = failures.getOrElseUpdate(
                  claim.at,
                  Problem(
                    "V204",
                    claim.at,
                    s"Commitment violated for ${cell.render(plan.schema)}.",
                    s"Expected ${expected.render(plan.schema)}. Got ${observed.render(plan.schema)}."
                  )
                )

    val dead = rules.flatMap: r =>
      (if r.alternative.isDefined then List(true, false) else List(true)).filterNot(branch =>
        reached.contains(r.at -> branch)
      ).map: branch =>
        val part =
          if !branch then "else branch" else if r.expectation then "expectation" else "handler"
        Problem(
          "V205",
          r.at,
          s"This $part can never match ${r.route.label}.",
          "Check the field types, allowed values and guard."
        )
    failures.values.toList ++ dead
