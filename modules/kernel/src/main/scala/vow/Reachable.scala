package vow

import vow.Explore.Report
import vow.Flow.State

import scala.collection.mutable
import scala.util.boundary
import scala.util.boundary.break

private[vow] object Reachable:
  final case class Event(index: Int, message: Flow.Message)
  final case class Node(cases: Vector[State], path: List[Event])
  final case class Edge(input: Event, dest: Int)

  def build(flow: Flow, cases: Int, budget: Int): Either[Report, Reachable] = boundary:
    if cases < 1 || cases > budget then
      break(Left(Report(3, "V403 Choose a positive case count within the analysis budget.")))
    val start = Vector.fill(cases)(Map.empty[String, Record])
    val ids   = mutable.Map(start -> 0)
    val nodes = mutable.ArrayBuffer(Node(start, Nil))
    val edges = Vector.newBuilder[Vector[Edge]]
    @scala.annotation.tailrec
    def visit(index: Int, remaining: Int): Int =
      if index >= nodes.size then remaining
      else
        val node     = nodes(index)
        val accepted = Vector.newBuilder[Edge]
        val next = node.cases.indices.foldLeft(remaining): (available, i) =>
          val state  = node.cases(i)
          val checks = if flow.finished(state) then Nil else flow.offers
          checks.foldLeft(available): (left, input) =>
            val limit = left - (cases - 1)
            val event = Event(i, input)
            flow.step(state, input, limit) match
              case Left(e) if e.code == "REJECT" => limit - e.cost
              case Left(e) =>
                val display = new Display(flow, node.cases)
                val status  = if e.code == "V403" then 3 else 1
                break(Left(Report(
                  status,
                  s"${e.code}  ${flow.name.text}\n\n${e.detail}\n\n" +
                    display.trace(node.path) + s"\n\nNext input\n  ${display.label(event)}"
                )))
              case Right(result) =>
                val updated = node.cases.updated(i, result.state)
                if flow.exceeded(updated).isEmpty then
                  val dest = ids.getOrElseUpdate(
                    updated, {
                      val id = nodes.size
                      val _  = nodes += Node(updated, event :: node.path)
                      id
                    }
                  )
                  val _ = accepted += Edge(event, dest)
                limit - result.cost
        val _ = edges += accepted.result()
        visit(index + 1, next)
    val left = visit(0, budget)
    Right(Reachable(flow, cases, nodes.toVector, edges.result(), left))

  final class Display(flow: Flow, end: Vector[State]):
    private val clocks = flow.clock.map(grid => end.map(grid.stretch))

    private def shift(i: Int, row: Record): Record =
      clocks.fold(row): maps =>
        row.copy(values = row.values.map:
          case Scalar.Moment(n) => Scalar.Moment(maps(i)(n))
          case scalar           => scalar
        )

    private def prefix(i: Int): String =
      if end.size == 1 then "" else s"[${i + 1}] "

    def label(event: Event): String =
      val moved = event.message.copy(data = shift(event.index, event.message.data))
      prefix(event.index) + flow.render(moved, flow.keys)

    def steps(events: List[Event]): String =
      events.zipWithIndex.map((event, i) => s"  ${i + 1}. ${label(event)}").mkString("\n")

    def states: String =
      val rows = end.zipWithIndex.flatMap: (state, i) =>
        flow.orderedActors.map: (id, actor) =>
          val value =
            state.get(id).fold("start")(r => shift(i, r).render(actor.plan.schema, flow.keys))
          (prefix(i) + id, value)
      val width = rows.map((label, _) => label.length).maxOption.getOrElse(0)
      rows.map((name, value) => s"  ${name.padTo(width, ' ')}  $value").mkString("\n")

    def trace(path: List[Event]): String =
      val history = if path.isEmpty then "At the start"
      else "How to reproduce\n" + steps(path.reverse)
      s"$history\n\nCurrent state\n$states"

final private[vow] case class Reachable(
    flow: Flow,
    count: Int,
    nodes: Vector[Reachable.Node],
    edges: Vector[Vector[Reachable.Edge]],
    remaining: Int
):
  def finished(i: Int): Boolean =
    nodes(i).cases.forall(flow.finished)

  lazy val deadlock: Option[Explore.Report] =
    edges.indices.find(i => edges(i).isEmpty && !finished(i)).map: stuck =>
      val node = nodes(stuck)
      val scope = if flow.open.isEmpty then "No allowed event can move the unfinished work forward."
      else "None of the supplied examples can move the unfinished work forward."
      val hint = if flow.open.nonEmpty then flow.inputScope else missingEvent(node)
      val pool =
        if count == 1 then "" else s" With $count cases, numbers in brackets identify each case."
      Explore.Report(
        1,
        s"V406  ${flow.name.text} is stuck.\n\n$scope$pool\n\n${display(stuck).trace(node.path)}\n\n$hint"
      )

  private def missingEvent(node: Reachable.Node): String =
    val known = flow.links.valuesIterator.map(_.target).toSet ++ flow.offers.map(_.port)
    val missing =
      for
        state       <- node.cases.iterator
        (id, actor) <- flow.actors.iterator
        rule        <- actor.plan.rules.iterator
        if !rule.expectation && rule.route.state == state.get(id).map(_.shape)
        if !known(Flow.Port(id, rule.route.input))
      yield id + "." + rule.route.input.name
    missing.distinct.take(2).toList match
      case event :: Nil => s"Check whether $event should be allowed."
      case _            => "Check which events can leave these states and whether shared limits block them."

  def coverage: String =
    val pool   = if count == 1 then "1 case" else s"$count cases"
    val states = if nodes.size == 1 then "1 reachable state" else s"${nodes.size} reachable states"
    val inputs = if flow.offers.size == 1 then "1 input" else s"${flow.offers.size} inputs"
    s"Explored $states and $inputs for $pool.\n${flow.inputScope}"

  def complete(bound: Int, any: Boolean): Explore.Report =
    val limited = flow.open.nonEmpty
    val verdict = if limited then "LIMITED" else "PASS"
    val unit    = if bound == 1 then "event" else "events"
    val who = if any then "For any finite number of cases, each case"
    else if count == 1 then "The case" else s"All $count cases"
    val action = if any || count == 1 then "finishes" else "finish"
    val result = s"$who $action within $bound accepted external $unit."
    val conclusion = if limited then
      s"With the supplied examples, ${result.head.toLower}${result.tail}"
    else result
    val evidence = if any then flow.inputScope else coverage
    Explore.Report(
      0,
      s"$verdict  ${flow.name.text}\n\n$conclusion\nNo deadlocks or endless loops found.\n\n$evidence"
    )

  def display(i: Int): Reachable.Display =
    new Reachable.Display(flow, nodes(i).cases)

  lazy val parents: Vector[List[Int]] =
    val incoming = Vector.fill(nodes.size)(List.newBuilder[Int])
    edges.indices.foreach: i =>
      edges(i).foreach: edge =>
        val _ = incoming(edge.dest) += i
    incoming.map(_.result())

  lazy val ranks: Map[Int, Int] =
    val remainingEdges = edges.map(_.size).toArray
    val rank           = mutable.Map.empty[Int, Int]
    val ready          = mutable.Queue.empty[Int]
    edges.indices.foreach: state =>
      if remainingEdges(state) == 0 then
        rank.update(state, 0)
        ready.enqueue(state)
    while ready.nonEmpty do
      val done = ready.dequeue()
      parents(done).foreach: parent =>
        remainingEdges(parent) -= 1
        if remainingEdges(parent) == 0 then
          rank.update(parent, 1 + edges(parent).map(step => rank(step.dest)).max)
          ready.enqueue(parent)
    rank.toMap
