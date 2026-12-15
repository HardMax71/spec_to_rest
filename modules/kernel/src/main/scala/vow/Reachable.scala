package vow

import vow.Explore.Report
import vow.Flow.State

import scala.collection.mutable
import scala.util.boundary
import scala.util.boundary.break

private[vow] object Reachable:
  final case class Node(cases: Vector[State], path: List[String])
  final case class Edge(input: String, dest: Int)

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
            def label: String =
              val prefix = if cases == 1 then "" else s"[${i + 1}] "
              prefix + flow.render(input, flow.keys)
            flow.step(state, input, limit) match
              case Left(e) if e.code == "REJECT" => limit - e.cost
              case Left(e) =>
                val status = if e.code == "V403" then 3 else 1
                break(Left(Report(
                  status,
                  s"${e.code} ${e.detail}\n${witness(flow, node)}\nInput: $label"
                )))
              case Right(result) =>
                val updated = node.cases.updated(i, result.state)
                if flow.exceeded(updated).isEmpty then
                  val event = label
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

  def witness(flow: Flow, node: Node): String =
    val rows = node.cases.zipWithIndex.map: (state, index) =>
      val prefix = if node.cases.size == 1 then "" else s"[${index + 1}] "
      prefix + flow.describe(state, flow.keys)
    val history = if node.path.isEmpty then "(start)" else node.path.reverse.mkString(" -> ")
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

  def deadlock: Option[Explore.Report] =
    edges.indices.find(i => edges(i).isEmpty && !finished(i)).map: stuck =>
      Explore.Report(1, s"V406 DEADLOCK | $summary\n${witness(stuck)}")

  def witness(i: Int): String =
    Reachable.witness(flow, nodes(i))

  def summary: String =
    val pool = if count == 1 then "" else s"$count cases | "
    s"${flow.name.text} | $pool${nodes.size} configurations | ${flow.offers.size} offers | ${flow.scope}"

  lazy val parents: Vector[List[Int]] =
    val incoming = Vector.fill(nodes.size)(List.newBuilder[Int])
    edges.indices.foreach: i =>
      edges(i).foreach: edge =>
        val _ = incoming(edge.dest) += i
    incoming.map(_.result())
