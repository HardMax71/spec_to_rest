package vow

import scala.collection.immutable.Queue

object Compare:
  final case class Report(changes: List[String], cases: Int, broken: Boolean):
    def render: String =
      val status = if changes.isEmpty then "UNCHANGED" else "CHANGED"
      val header =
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
            "Map existing records and outstanding requests before comparing decisions."
          ))
        case None => compare(prior, current, budget)

  private def incompatible(a: Schema, b: Schema): Option[String] =
    def publicShapes(s: Schema): Map[String, Shape] =
      List("state" -> s.states, "input" -> s.inputs, "request" -> s.requests)
        .flatMap((category, shapes) => shapes.map(s => (category + " " + s.name) -> s)).toMap
    def changed[A](left: Map[String, A], right: Map[String, A]): Option[String] =
      (left.keySet ++ right.keySet).toList.sorted.find(k => !left.get(k).equals(right.get(k)))
    if a.key != b.key then Some(s"Identity changed from ${a.key} to ${b.key}.")
    else
      changed(a.domains, b.domains).map(k => s"Type '$k' changed.")
        .orElse(changed(publicShapes(a), publicShapes(b)).map(k => s"Changed $k."))

  final private case class Difference(
      cell: Cell,
      before: Outcome,
      after: Outcome,
      breaksClaim: Boolean
  )

  private def compare(old: Plan, next: Plan, budget: Int): Either[Problem, Report] =
    val pivots = (Examples.pivots(old) ++ Examples.pivots(next)).distinct.sorted
    val routes =
      if old.fallback != next.fallback then old.schema.routes
      else (old.rules ++ next.rules).map(_.route).distinct
    val spaces = routes.sortBy(_.label).map(new Examples.Space(_, old.schema, pivots))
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
          val before = c.decide(old)
          val after  = c.decide(next)
          before match
            case Outcome.Commit(to, _) if !c.state.contains(to) =>
              val _ = edges += c.state -> (c.input -> to)
            case _ => ()
          if before != after then
            val claimed = old.rulesFor(c.route).exists(r => r.expectation && c.choose(r).isDefined)
            val _       = differences += Difference(c, before, after, claimed)
      val histories = shortest(edges.result().groupMap(_._1)(_._2))
      val deltas    = differences.result()
      val groups    = deltas.groupBy(d => (d.cell.route.label, d.breaksClaim)).toList.sortBy(_._1)
      val changes = groups.map: (_, ds) =>
        val best = ds.minBy(d => histories.get(d.cell.state).fold(Int.MaxValue)(_.size))
        render(old.schema, histories.get(best.cell.state), best)
      def commitments(plan: Plan): Set[Rule] =
        plan.rules.filter(_.expectation).map(_.copy(at = Position(0, 0))).toSet
      val review = Option.when(!commitments(old).equals(commitments(next)))(
        "REVIEW | Required expectations changed. Check the owner's approval."
      )
      Right(Report(review.toList ++ changes, total.toInt, deltas.exists(_.breaksClaim)))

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

  private def render(schema: Schema, prefix: Option[History], diff: Difference): String =
    val tag = if diff.breaksClaim then "BROKEN EXPECTATION" else "CHANGE"
    val history = prefix match
      case None        => "  Typed state only. No replay found in the prior sample graph."
      case Some(Nil)   => "  New case"
      case Some(steps) => "  Prior history: " + steps.reverse.map(_.render(schema)).mkString(" -> ")
    List(
      s"$tag | ${diff.cell.render(schema)}",
      history,
      "  Before: " + diff.before.render(schema),
      "  After:  " + diff.after.render(schema)
    ).mkString("\n")
