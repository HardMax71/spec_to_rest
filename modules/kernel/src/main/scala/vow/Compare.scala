package vow

import scala.collection.immutable.Queue

object Compare:
  final case class Report(
      changes: List[String],
      cases: Int,
      broken: Boolean,
      migration: Option[String] = None
  ):
    def render: String =
      val header = migration match
        case Some(label) =>
          val status = if broken then "NOT PRESERVED" else "PRESERVED"
          s"$status | $label | $cases representative inputs | prior states and events only"
        case None =>
          val status = if changes.isEmpty then "UNCHANGED" else "CHANGED"
          s"$status | $cases representative inputs | all compatible states, including unfinished work"
      (header :: changes).mkString("\n")

  def apply(old: Verify.Checked, next: Verify.Checked, budget: Int): Either[Problem, Report] =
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
        case None => compare(old, current, budget, None)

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

  private[vow] def migrated(mapping: Migration, budget: Int): Either[Problem, Report] =
    compare(mapping.previous, mapping.next, budget, Some(mapping))

  private[vow] def inputs(old: Plan, next: Plan, migration: Option[Migration]): Examples.Inputs =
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
    new Examples.Inputs(old.schema, routes.toSet, pivots, exact)

  private def compare(
      previous: Verify.Checked,
      next: Plan,
      budget: Int,
      migration: Option[Migration]
  ): Either[Problem, Report] =
    val old    = previous.plan
    val spaces = inputs(old, next, migration).spaces
    val total  = spaces.map(_.size).sum
    if total > budget then
      Left(next.module.error(
        "V304",
        s"Comparison needs $total inputs. Raise --budget above $budget."
      ))
    else
      val edges       = List.newBuilder[(Option[Record], (Record, Record))]
      val differences = List.newBuilder[Difference]
      spaces.foreach: space =>
        space.cells.foreach: c =>
          val before   = c.decide(old)
          val expected = migration.fold(before)(_.outcome(before))
          val after    = migration.fold(c)(_.cell(c)).decide(next)
          before match
            case Outcome.Commit(to, _) if !c.state.contains(to) =>
              val _ = edges += c.state -> (c.input -> to)
            case _ => ()
          if expected != after then
            val claimed = old.rulesFor(c.route).exists(r => r.expectation && c.choose(r).isDefined)
            val _       = differences += Difference(c, before, after, claimed)
      val histories = shortest(edges.result().groupMap(_._1)(_._2))
      val deltas    = differences.result()
      val groups    = deltas.groupBy(d => (d.cell.route.label, d.breaksClaim)).toList.sortBy(_._1)
      val changes = groups.map: (_, ds) =>
        val best = ds.minBy(d => histories.get(d.cell.state).fold(Int.MaxValue)(_.size))
        render(old.schema, histories.get(best.cell.state), best, migration)
      def expectations(plan: Plan): Set[Rule] =
        plan.rules.filter(_.expectation).map(_.copy(at = Position(0, 0))).toSet
      val review = Option.when(!expectations(old).equals(expectations(next)))(
        "REVIEW | Expectation declarations differ. Check the owner's approval."
      )
      val label =
        migration.map(_ => s"${old.module.text}.${old.process} v${old.version} -> v${next.version}")
      val replayChanges = previous.runs.flatMap: run =>
        run.decisions.iterator.zipWithIndex.flatMap { case (step, index) =>
          val mapped   = migration.fold(step.cell)(_.cell(step.cell))
          val expected = migration.fold(step.outcome)(_.outcome(step.outcome))
          val actual   = mapped.decide(next)
          Option.when(actual != expected):
            List(
              s"BROKEN EXPECTATION | ${run.label} step ${index + 1}",
              "  Input: " + mapped.render(next.schema, run.keys),
              "  Expected: " + expected.render(next.schema, run.keys),
              "  After:  " + actual.render(next.schema, run.keys)
            ).mkString("\n")
        }.nextOption()
      val historyChanges = old.histories.flatMap: history =>
        val input = migration.fold(history)(history.translate)
        input.replay(next).left.toOption.map(p => s"BROKEN EXPECTATION | ${p.message} ${p.hint}")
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
      Right(Report(
        duties.map(_.render) ++ Requirements.review(old, next) ++ review
          .toList ++ examples ++ regressions ++ changes,
        total.toInt,
        broken,
        label
      ))

  private def reviewExamples(old: Plan, next: Plan): List[String] =
    def examples(plan: Plan) =
      val ordinary = plan.scenarios.flatMap: scenario =>
        val data = scenario.steps.map(step => step.input -> step.expected)
        scenario.name.map(n => n.text -> Left((scenario.initial, scenario.keys, data)))
      val journals = plan.histories.map: history =>
        val data = history.steps.map(step => step.input -> step.expected)
        history.label -> Right(history.keys -> data)
      (ordinary ++ journals).toMap
    val before = examples(old)
    val after  = examples(next)
    (before.keySet ++ after.keySet).toList.sorted.flatMap: name =>
      (before.get(name), after.get(name)) match
        case (Some(_), None) => Some(s"REVIEW | Previous example '$name' is no longer declared.")
        case (None, Some(_)) => Some(s"REVIEW | New example '$name'.")
        case (a, b)          => Option.unless(a == b)(s"REVIEW | Example '$name' changed.")

  private type History = List[Record]
  private type Key     = Option[Record]

  private def shortest(edges: Map[Key, List[(Record, Record)]]): Map[Key, History] =
    @scala.annotation.tailrec
    def visit(queue: Queue[Key], paths: Map[Key, History]): Map[Key, History] =
      queue.dequeueOption match
        case None => paths
        case Some((here, rest)) =>
          val (pending, known) = edges.getOrElse(here, Nil).foldLeft((rest, paths)) {
            case (acc @ (todo, seen), (event, to)) =>
              val dest = Some(to)
              if seen.contains(dest) then acc
              else (todo.enqueue(dest), seen.updated(dest, event :: paths(here)))
          }
          visit(pending, known)
    visit(Queue(None), Map(None -> Nil))

  private def render(
      schema: Schema,
      prefix: Option[History],
      diff: Difference,
      migration: Option[Migration]
  ): String =
    val tag = if diff.breaksClaim then "BROKEN EXPECTATION" else "CHANGE"
    val history = prefix match
      case None        => "  Typed state only. No replay found in the prior sample graph."
      case Some(Nil)   => "  New case"
      case Some(steps) => "  Prior history: " + steps.reverse.map(_.render(schema)).mkString(" -> ")
    val before = List(
      s"$tag | ${diff.cell.render(schema)}",
      history,
      "  Before: " + diff.before.render(schema)
    )
    val mapped = migration.toList.flatMap: m =>
      List(
        "  Mapped input: " + m.cell(diff.cell).render(m.next.schema),
        "  Expected: " + m.outcome(diff.before).render(m.next.schema)
      )
    val after = "  After:  " + diff.after.render(migration.fold(schema)(_.next.schema))
    (before ++ mapped :+ after).mkString("\n")
