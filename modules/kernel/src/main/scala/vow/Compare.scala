package vow

import scala.collection.immutable.Queue

object Compare:
  final case class Report(
      changes: List[String],
      cases: Int,
      broken: Boolean,
      title: String,
      conclusion: String,
      scope: String,
      additions: List[String] = Nil
  ):
    def render: String =
      val verdict = if broken then "ERROR"
      else if changes.isEmpty && additions.isEmpty then "PASS" else "REVIEW"
      val inputs = if cases == 1 then "1 representative input" else s"$cases representative inputs"
      val header = s"$verdict  $title\n\n$conclusion"
      (((header :: changes) :+ s"Checked $inputs $scope.") ++ additions).mkString("\n\n")

  def apply(old: Verify.Checked, next: Verify.Checked, budget: Int): Either[Problem, Report] =
    compatible(old, next).flatMap(_ => compare(old, next.plan, budget, None, Migration.Coverage()))

  private[vow] def compatible(old: Verify.Checked, next: Verify.Checked): Either[Problem, Unit] =
    val prior   = old.plan
    val current = next.plan
    if !old.proved || !next.proved then
      Left(current.module.error(
        "V301",
        "Cannot compare unresolved programs.",
        "Raise --budget first."
      ))
    else if prior.module.text != current.module.text || prior.process != current.process then
      Left(current.module.error(
        "V302",
        s"Expected module ${prior.module.text}, process ${prior.process}."
      ))
    else
      incompatible(prior.schema, current.schema) match
        case Some(detail) =>
          Left(current.module.error(
            "V303",
            "Incompatible public schema. " + detail,
            "Supply --migration with a mapping for existing states, events and pending requests."
          ))
        case None => Right(())

  private def incompatible(a: Schema, b: Schema): Option[String] =
    def publicShapes(s: Schema): Map[String, Shape] =
      List("state" -> s.states, "input" -> s.inputs, "request" -> s.requests)
        .flatMap((category, shapes) => shapes.map(shape => (category + " " + shape.name) -> shape)).toMap
    def changed[A](left: Map[String, A], right: Map[String, A]): Option[String] =
      (left.keySet ++ right.keySet).toList.sorted.find(k => !left.get(k).equals(right.get(k)))
    if a.key != b.key then Some(s"Identity changed from ${a.key} to ${b.key}.")
    else
      changed(a.domains, b.domains).map(k => s"Type '$k' changed.")
        .orElse(changed(a.aliases, b.aliases).map(k => s"Imported name for '$k' changed."))
        .orElse(changed(publicShapes(a), publicShapes(b)).map(k => s"Changed $k."))

  final private case class Difference(
      cell: Cell,
      before: Outcome,
      after: Outcome,
      breaksClaim: Boolean
  )

  private[vow] def inputs(
      old: Plan,
      next: Plan,
      migration: Option[Migration],
      coverage: Examples.Coverage = Map.empty
  ): Examples.Inputs =
    val pivots = (Examples.pivots(old) ++ Examples.pivots(next) ++ migration.toList.flatMap(
      _.constants
    )).distinct.sorted
    val routes =
      if old.fallback != next.fallback then old.schema.routes
      else
        val current = migration.fold(next.rules.map(_.route))(_.priorRoutes)
        (old.rules.map(_.route) ++ current).distinct
    val exact = Examples.calculated(old) ++ Examples.calculated(next) ++ migration.toList.flatMap(
      _.calculated
    )
    new Examples.Inputs(old.schema, routes.toSet, pivots, exact, coverage)

  private[vow] def compare(
      previous: Verify.Checked,
      next: Plan,
      budget: Int,
      migration: Option[Migration],
      coverage: Migration.Coverage
  ): Either[Problem, Report] =
    val old    = previous.plan
    val spaces = inputs(old, next, migration, coverage.previous).spaces
    val total  = spaces.map(_.size).sum
    if total > budget then
      Left(next.module.error(
        "V304",
        s"Comparison needs $total inputs. Raise --budget above $budget."
      ))
    else
      val edges       = List.newBuilder[Edge]
      val differences = List.newBuilder[Difference]
      spaces.foreach: space =>
        space.cells.foreach: c =>
          val before   = c.decide(old)
          val expected = migration.fold(before)(_.outcome(before))
          val after    = migration.fold(c)(_.cell(c)).decide(next)
          before match
            case Outcome.Commit(to, _) if !c.state.contains(to) =>
              val _ = edges += Edge(c.state, c.input, to)
            case _ => ()
          if expected != after then
            val claimed = old.rulesFor(c.route).exists(r => r.expectation && c.choose(r).isDefined)
            val _       = differences += Difference(c, before, after, claimed)
      val deltas    = differences.result()
      val histories = shortest(old, edges.result(), deltas.flatMap(_.cell.state))
      val groups =
        deltas.groupBy(d => (d.cell.route.label, d.breaksClaim)).toList.sortBy((group, _) => group)
      val samples = groups.map: (_, ds) =>
        val best = ds.minBy(d => histories.get(d.cell.state).fold(Int.MaxValue)(_.size))
        (best, histories.get(best.cell.state))
      val versions = s"v${old.version} -> v${next.version}"
      val replayChanges = previous.replays.examples.flatMap: run =>
        run.decisions.iterator.zipWithIndex.flatMap { case (step, index) =>
          val mapped   = migration.fold(step.cell)(_.cell(step.cell))
          val expected = migration.fold(step.outcome)(_.outcome(step.outcome))
          val actual   = mapped.decide(next)
          Option.when(actual != expected):
            List(
              s"${run.label} step ${index + 1}",
              mapped.describe(next.schema, run.keys),
              "  Expected  " + expected.describe(next.schema, run.keys),
              "  After     " + actual.describe(next.schema, run.keys)
            ).mkString("\n")
        }.nextOption()
      val historyChanges = old.histories.flatMap: history =>
        val input = migration.fold(history)(history.translate)
        input.replay(next).left.toOption.map(p => s"${p.message} ${p.hint}")
      val regressions = replayChanges ++ historyChanges
      val examples    = reviewExamples(old, next)
      val duties =
        if old.commitments.isEmpty && next.commitments.isEmpty then Nil
        else CommitmentChange.check(old, next, migration)
      val broken =
        duties.exists(_.failure.nonEmpty) || regressions.nonEmpty || (if migration.isDefined then
                                                                        deltas.nonEmpty
                                                                      else
                                                                        deltas.exists(_.breaksClaim)
        )
      val host = Requirements.review(old, next)
      val status = if migration.isDefined then
        if broken then "The migration breaks an existing guarantee."
        else "Existing decisions and commitments survive the migration."
      else if broken then "The new version breaks an existing guarantee."
      else if samples.isEmpty then "Both versions make the same decisions."
      else "These examples show where the decision changed."
      val policies = duties.map(_.render)
      val obligations = Option.when(host.nonEmpty)(host.mkString(
        "Changes to application requirements\n  ",
        "\n  ",
        ""
      ))
      val removed = old.fixed.diff(next.fixed)
      val fixed = Option.when(removed.nonEmpty)(
        "No longer declared fixed: " + removed.map(_.name).mkString(", ") + "."
      )
      val reviewNotes =
        policies ++ obligations.toList ++ reviewExpectations(old, next) ++ fixed.toList ++ examples
      val decisions = samples.map((d, history) => describe(old.schema, history, d, migration))
      val scope = if migration.isDefined then "for the previous version's states and events"
      else "including unfinished work"
      val changes = decisions ++ regressions.map("Previous example failed\n  " + _) ++ reviewNotes
      val report =
        Report(changes, total.toInt, broken, s"${old.module.text} $versions", status, scope)
      migration match
        case Some(mapping) if !broken =>
          UpgradeReview(mapping, budget, coverage.additions).map(notes =>
            report.copy(additions = notes)
          )
        case _ => Right(report)

  private def reviewExpectations(old: Plan, next: Plan): List[String] =
    def declarations(plan: Plan): Map[Rule, Position] =
      plan.rules.collect {
        case rule if rule.expectation => rule.copy(at = Position(0, 0)) -> rule.at
      }.toMap
    val before = declarations(old)
    val after  = declarations(next)
    def describe(rules: Map[Rule, Position], change: String, version: String): List[String] =
      rules.toList.sortBy((rule, at) => (at.line, at.column, rule.route.label)).map: (rule, at) =>
        s"  $change ${rule.route.label} ($version version, line ${at.line})"
    val removed = describe(before -- after.keySet, "Removed", "previous")
    val added   = describe(after -- before.keySet, "Added", "new")
    val changes = removed ++ added
    Option.when(changes.nonEmpty)(
      changes.mkString("Review the changes to expectations with the policy owner.\n", "\n", "")
    ).toList

  private def reviewExamples(old: Plan, next: Plan): List[String] =
    def examples(plan: Plan) =
      val ordinary = plan.scenarios.flatMap: scenario =>
        val data = scenario.steps.map(step => step.input -> step.expected)
        scenario.name.map(n => n.text -> Left((scenario.initial, scenario.identities, data)))
      val journals = plan.histories.map: history =>
        val data = history.steps.map(step => step.input -> step.expected)
        history.label -> Right(history.keys -> data)
      (ordinary ++ journals).toMap
    val before = examples(old)
    val after  = examples(next)
    (before.keySet ++ after.keySet).toList.sorted.flatMap: name =>
      (before.get(name), after.get(name)) match
        case (Some(_), None) => Some(s"Previous example '$name' is no longer declared.")
        case (None, Some(_)) => Some(s"New example '$name'.")
        case (a, b)          => Option.unless(a == b)(s"Example '$name' changed.")

  private type History = List[Record]
  private type Key     = Option[Record]

  final case class Edge(previous: Option[Record], input: Record, next: Record)

  // Two solver regions can choose different values for a copied field. Try the
  // reported values in a real opening event before declaring a path unknown.
  private def openings(plan: Plan, transitions: List[Edge], targets: List[Record]): List[Edge] =
    val initial  = transitions.filter(_.previous.isEmpty)
    val existing = initial.map(_.next).toSet
    val templates = initial.flatMap: edge =>
      val cell = Cell(None, edge.input)
      cell.selection(plan).toList.flatMap: answer =>
        answer.action match
          case Action.Move(next, _) => List(next.shape -> (next.args, edge.input))
          case Action.Reject(_)     => Nil
    val byShape = templates.groupMap((shape, _) => shape)((_, template) => template)
    targets.distinct.filterNot(existing).flatMap: target =>
      byShape.getOrElse(target.shape, Nil).iterator.flatMap: (terms, input) =>
        val values = terms.zip(target.values).foldLeft(input.values):
          case (fields, (Atom.Slot(index), value)) => fields.updated(index, value)
          case (fields, _)                         => fields
        val event = input.copy(values = values)
        Cell(None, event).decide(plan) match
          case Outcome.Commit(next, _) if next == target => Some(Edge(None, event, next))
          case _                                         => None
      .nextOption()

  private[vow] def shortest(
      plan: Plan,
      transitions: List[Edge],
      targets: List[Record]
  ): Map[Key, History] =
    val edges = (transitions ++ openings(plan, transitions, targets)).groupBy(_.previous)
    @scala.annotation.tailrec
    def visit(queue: Queue[Key], paths: Map[Key, History]): Map[Key, History] =
      queue.dequeueOption match
        case None => paths
        case Some((here, rest)) =>
          val (pending, known) = edges.getOrElse(here, Nil).foldLeft((rest, paths)) {
            case (acc @ (todo, seen), edge) =>
              val dest = Some(edge.next)
              if seen.contains(dest) then acc
              else (todo.enqueue(dest), seen.updated(dest, edge.input :: paths(here)))
          }
          visit(pending, known)
    visit(Queue(None), Map(None -> Nil))

  private def describe(
      schema: Schema,
      prefix: Option[History],
      diff: Difference,
      migration: Option[Migration]
  ): String =
    val prior = prefix match
      case None      => "No sequence leading to this state was found in the previous version.\n"
      case Some(Nil) => ""
      case Some(events) =>
        events.reverse.zipWithIndex.map((r, i) => s"  ${i + 1}. ${r.render(schema)}").mkString(
          "How to reach this state in the previous version\n",
          "\n",
          "\n\n"
        )
    val expected = migration.fold(""): m =>
      val input = m.cell(diff.cell).describe(m.next.schema)
      s"\n\nAfter translating the input\n$input\n  Expected  ${m.outcome(diff.before).describe(m.next.schema)}"
    val reason = if diff.breaksClaim then "A previous expectation failed.\n" else ""
    val after  = diff.after.describe(migration.fold(schema)(_.next.schema))
    s"$reason$prior${diff.cell.describe(schema)}\n\n  Before    ${diff.before.describe(schema)}$expected\n  After     $after"
