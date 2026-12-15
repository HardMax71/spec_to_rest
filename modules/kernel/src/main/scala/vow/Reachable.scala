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
                  s"${e.code} ${e.detail}\n${display.witness(node)}\nInput: ${display.label(event)}"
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

    def witness(node: Node): String =
      val rows = node.cases.zipWithIndex.map: (state, i) =>
        val data = state.map((actor, row) => actor -> shift(i, row))
        prefix(i) + flow.describe(data, flow.keys)
      val history = if node.path.isEmpty then "(start)"
      else node.path.reverseIterator.map(label).mkString(" -> ")
      s"Path: $history\nAt: ${rows.mkString(" | ")}"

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
      Explore.Report(1, s"V406 DEADLOCK | $summary\n${witness(stuck)}")

  def display(i: Int): Reachable.Display =
    new Reachable.Display(flow, nodes(i).cases)

  def witness(i: Int): String =
    display(i).witness(nodes(i))

  def summary: String =
    val pool = if count == 1 then "" else s"$count cases | "
    s"${flow.name.text} | $pool${nodes.size} configurations | ${flow.offers.size} offers | ${flow.scope}"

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
