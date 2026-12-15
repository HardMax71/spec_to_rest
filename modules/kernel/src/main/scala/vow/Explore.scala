package vow

import vow.Flow.Message
import vow.Flow.State

import scala.collection.mutable
import scala.util.boundary
import scala.util.boundary.break

private[vow] object Explore:
  final case class Report(status: Int, text: String)
  private type Edges = mutable.LinkedHashMap[State, List[(Message, State)]]

  def apply(flow: Flow, budget: Int, proof: Option[String]): Report = boundary:
    val empty = Map.empty[String, Record]
    val paths = mutable.Map(empty -> List.empty[Message])
    val work  = mutable.Queue(empty)
    val edges = mutable.LinkedHashMap.empty[State, List[(Message, State)]]
    def trace(events: List[Message]): String =
      events.map(flow.render(_, flow.keys)).mkString(" -> ")
    def witness(state: State): String =
      s"Path: ${trace(paths(state).reverse)}\nAt: ${flow.describe(state, flow.keys)}"
    @scala.annotation.tailrec
    def visit(remaining: Int): Unit =
      if work.nonEmpty then
        val state       = work.dequeue()
        val transitions = List.newBuilder[(Message, State)]
        val checks      = if flow.finished(state) then Nil else flow.offers
        val next = checks.foldLeft(remaining): (left, input) =>
          flow.step(state, input, left) match
            case Left(failure) if failure.code == "REJECT" => left - failure.cost
            case Left(failure) =>
              val status = if failure.code == "V403" then 3 else 1
              break(Report(
                status,
                s"${failure.code} ${failure.detail}\n${witness(state)}\nInput: ${flow.render(input, flow.keys)}"
              ))
            case Right(result) =>
              val _ = transitions += input -> result.state
              if !paths.contains(result.state) then
                paths.update(result.state, input :: paths(state))
                work.enqueue(result.state)
              left - result.cost
        edges.update(state, transitions.result())
        visit(next)
    visit(budget)
    val unreachable = flow.actors.toList.sortBy(_._1).flatMap: (id, actor) =>
      val seen = edges.keysIterator.flatMap(_.get(id).map(_.shape.name)).toSet
      actor.plan.schema.states.filterNot(s => seen(s.name)).map(s => id + "." + s.name)
    val scope = if flow.open.nonEmpty then "SAMPLES ONLY | accept permits additional payloads"
    else "closed inputs"
    val summary =
      s"${flow.name.text} | ${edges.size} configurations | ${flow.offers.size} offers | $scope"
    val unused = Option.when(unreachable.nonEmpty)(
      "\nUNREACHABLE under offers | " + unreachable.mkString(", ")
    ).getOrElse("")
    edges.iterator.collectFirst { case (s, Nil) if !flow.finished(s) => s } match
      case Some(stuck) => Report(1, s"V406 DEADLOCK | $summary\n${witness(stuck)}$unused")
      case None =>
        val solved = ranks(edges)
        solved.get(empty) match
          case Some(bound) =>
            val text =
              proof.fold(s"TERMINATES | $summary | at most $bound accepted external events$unused"):
                digest =>
                  certificate(flow, edges, solved, bound, digest)
            Report(0, text)
          case None =>
            val seen = mutable.LinkedHashMap.empty[State, Message]
            @scala.annotation.tailrec
            def cycle(state: State): State =
              if seen.contains(state) then state
              else
                val (input, next) = edges(state).filterNot(entry => solved.contains(entry._2)).head
                seen.update(state, input)
                cycle(next)
            val loop   = cycle(empty)
            val repeat = trace(seen.iterator.dropWhile(_._1 != loop).map(_._2).toList)
            Report(
              1,
              s"V407 POSSIBLE LIVELOCK | $summary\n${witness(loop)}\nRepeat: $repeat$unused"
            )

  private def certificate(
      flow: Flow,
      edges: Edges,
      rank: Map[State, Int],
      bound: Int,
      digest: String
  ): String =
    val ids = edges.keysIterator.zipWithIndex.toMap
    val rows = edges.iterator.map: (state, steps) =>
      val done       = if flow.finished(state) then "True" else "False"
      val successors = steps.map((_, dest) => ids(dest)).mkString("[", ", ", "]")
      s"(${rank(state)}, $done, $successors)"
    val table = rows.mkString("[", ",\n     ", "]")
    raw"""theory Vow_Certificate
      |  imports Flow
      |begin
      |
      |definition flow_sha256 :: string where "flow_sha256 = ''$digest''"
      |definition reachable :: flow_table where
      |  "reachable =
      |    $table"
      |
      |lemma certified: "table_ok reachable"
      |  by (simp add: reachable_def table_ok_def)
      |
      |theorem no_infinite_path:
      |  "\<not> (\<forall>n::nat. graph_step reachable (f n) (f (Suc n)))"
      |  by (rule graph_finite[OF certified])
      |
      |theorem completion:
      |  assumes "run_steps (graph_step reachable) 0 n y"
      |    and "\<not> (\<exists>j. graph_step reachable y j)"
      |  shows "graph_final reachable y \<and> n \<le> $bound"
      |  using graph_completion[OF certified assms] by (simp add: reachable_def)
      |
      |end""".stripMargin

  private def ranks(edges: Edges): Map[State, Int] =
    val parents = mutable.Map.empty[State, List[State]].withDefaultValue(Nil)
    val count   = mutable.Map.empty[State, Int]
    val rank    = mutable.Map.empty[State, Int]
    val ready   = mutable.Queue.empty[State]
    edges.foreach: (state, steps) =>
      count.update(state, steps.size)
      steps.foreach: (_, child) =>
        parents.update(child, state :: parents(child))
      if steps.isEmpty then
        rank.update(state, 0)
        ready.enqueue(state)
    while ready.nonEmpty do
      val done = ready.dequeue()
      parents(done).foreach: parent =>
        count.update(parent, count(parent) - 1)
        if count(parent) == 0 then
          rank.update(parent, 1 + edges(parent).map(step => rank(step._2)).max)
          ready.enqueue(parent)
    rank.toMap
