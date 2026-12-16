package vow

object Verify:
  val DefaultBudget = 200000

  final class Checked private[Verify] (
      val plan: Plan,
      val examined: Int,
      val unresolved: List[Problem],
      private[vow] val replays: Scenario.Replays,
      private[vow] val solved: Map[Route, Vector[Cell]]
  ):
    def proved: Boolean =
      unresolved.isEmpty

  final private case class Progress(
      count: Int = 0,
      skipped: BigInt = BigInt(0),
      errors: List[Problem] = Nil,
      pending: List[Problem] = Nil
  )

  def apply(plan: Plan, budget: Int = DefaultBudget): Either[List[Problem], Checked] =
    inspectRoutes(plan, budget, None)

  private[vow] def check(
      plan: Plan,
      budget: Int,
      solved: Map[Route, Vector[Cell]]
  ): Either[List[Problem], Checked] =
    inspectRoutes(plan, budget, Some(solved))

  private def inspectRoutes(
      plan: Plan,
      budget: Int,
      coverage: Option[Examples.Coverage]
  ): Either[List[Problem], Checked] =
    val solved = coverage.getOrElse(Map.empty)
    val inputs = Examples.inputs(plan, solved)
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
      val space      = inputs.space(route)
      val size       = space.size
      val incomplete = route.fields.nonEmpty && coverage.exists(!_.contains(route))
      if incomplete || size > budget - acc.count then
        val blocked = acc.copy(skipped = acc.skipped + size)
        val at      = rules.headOption.fold(plan.module.at)(_.at)
        val count = if incomplete then "more inputs than the remaining budget allows"
        else if size == BigInt(1) then "1 representative input" else s"$size representative inputs"
        val where = route.state.fold("at the start")(s => s"in ${s.name}")
        val issue = Problem(
          "V202",
          at,
          s"Checking ${route.input.name} $where needs $count."
        )
        if route.fields.exists(f => exact(f.kind)) then
          blocked.copy(errors = issue.copy(hint = "Cannot prove arithmetic bounds.") :: acc.errors)
        else if rules.count(!_.expectation) > 1 then
          blocked.copy(errors =
            issue.copy(hint = "Cannot rule out overlapping handlers.") :: acc.errors
          )
        else blocked.copy(pending = issue :: acc.pending)
      else
        val failures = inspect(plan, rules, space.cells)
        acc.copy(count = acc.count + size.toInt, errors = failures ::: acc.errors)
    }
    val required = report.skipped + report.count
    val capped = coverage.exists(rows =>
      inputs.routes.exists(route => route.fields.nonEmpty && !rows.contains(route))
    )
    def explain(issues: List[Problem]): List[Problem] =
      issues.reverse.map: issue =>
        if issue.code != "V202" then issue
        else
          val advice = if capped then
            if budget < DefaultBudget then s"Run again without --budget $budget or raise the limit."
            else s"Raise --budget above $budget or simplify the rules."
          else if !required.isValidInt then
            "This exceeds the largest possible budget. Narrow the field ranges or simplify the rules."
          else if required <= DefaultBudget then
            s"Run again without --budget $budget or use --budget $required to check all rules."
          else
            s"Checking all rules needs --budget $required. Narrow the field ranges to reduce the work."
          issue.copy(hint = List(issue.hint, advice).filter(_.nonEmpty).mkString(" "))
    if report.errors.nonEmpty then Left(explain(report.errors) ++ explain(report.pending))
    else
      Scenario.verify(plan, plan.scenarios, plan.histories, budget).map: replays =>
        new Checked(plan, report.count, explain(report.pending), replays, solved)

  private def inspect(plan: Plan, rules: List[Rule], cells: Iterator[Cell]): List[Problem] =
    val (claims, handlers) = rules.partition(_.expectation)
    val instructions       = new DecisionCompiler.Handlers(handlers)
    val owners             = handlers.flatMap(_.owner).distinct
    val overlap            = owners.nonEmpty && (owners.size > 1 || handlers.exists(_.owner.isEmpty))
    val reached            = scala.collection.mutable.Set.empty[(Position, Boolean)]
    val failures           = scala.collection.mutable.LinkedHashMap.empty[Position, Problem]
    if overlap then
      owners.foreach: at =>
        val _ =
          failures.put(at, Problem("V212", at, "More than one handler owns this state and event."))
    cells.foreach: cell =>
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
      val selected = instructions.applicable(cell)
      if selected.isEmpty then
        owners.foreach: at =>
          val _ = failures.getOrElseUpdate(
            at,
            Problem(
              "V213",
              at,
              s"No answer for ${cell.route.label}.",
              cell.describe(plan.schema) + "\n\nAdd the missing outcome or reject it explicitly."
            )
          )
      selected match
        case Cell.Selection(first, _) :: Cell.Selection(second, _) :: _ =>
          val _ = failures.getOrElseUpdate(
            second.at,
            Problem(
              "V203",
              second.at,
              s"Overlapping handlers. The other handler is on line ${first.at.line}.",
              s"${cell.describe(plan.schema)}\n\nBoth rules apply. Make the guards disjoint."
            )
          )
        case _ =>
          val actual = selected.headOption.fold[Action](Action.Reject(plan.fallback))(_.action)
          val at     = selected.headOption.fold(plan.fallbackAt)(_.rule.at)
          if plan.commitments.nonEmpty then
            val result = cell.outcome(actual)
            plan.commitments.foreach: duty =>
              duty.violation(cell, result, plan.schema).foreach: message =>
                val _ = failures.getOrElseUpdate(
                  duty.name.at,
                  Problem(
                    "V210",
                    at,
                    s"Commitment ${duty.name.text} failed.",
                    s"${cell.describe(plan.schema)}\n\n$message\n\n  Actual    ${result.describe(plan.schema)}\n\nCheck the commitment on line ${duty.name.at.line}."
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
                    s"${plan.process} did not meet this expectation.",
                    s"""${cell.describe(plan.schema)}
                       |
                       |  Expected  ${expected.describe(plan.schema)}
                       |  Actual    ${observed.describe(plan.schema)}
                       |
                       |Check the ${if selected.isEmpty then "fallback" else "rule"} on line ${at
                        .line}.""".stripMargin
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
