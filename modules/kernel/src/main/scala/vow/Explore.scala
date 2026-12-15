package vow

import scala.collection.mutable

private[vow] object Explore:
  final case class Report(status: Int, text: String)

  def apply(
      flow: Flow,
      budget: Int,
      proof: Option[String],
      cases: Option[Int],
      all: Boolean
  ): Report =
    InputDomain.analyze(flow, all, budget)((graph, groups) =>
      if cases == Some(1) && (graph.deadlock.isDefined || !ranks(graph).contains(0))
      then Some(analyze(graph, None, false))
      else Countdown.check(graph, groups, cases, false, proof)
    ): closed =>
      if closed.offers.isEmpty then
        Report(3, "V408 No sample offers. Use --all-inputs to explore the accepted events.")
      else if (proof.isDefined || cases.isEmpty) && closed.open.nonEmpty then
        Report(3, "V408 Cannot certify sampled inputs. Use --all-inputs or a closed set of offers.")
      else
        Reachable.build(closed, cases.getOrElse(1), budget).fold(
          identity,
          analyze(_, proof, cases.isEmpty)
        )

  private def analyze(graph: Reachable, proof: Option[String], any: Boolean): Report =
    val flow = graph.flow
    val unreachable = flow.actors.toList.sortBy(_._1).flatMap: (id, actor) =>
      val seen = graph.nodes.iterator.flatMap(_.cases).flatMap(_.get(id).map(_.shape.name)).toSet
      actor.plan.schema.states.filterNot(s => seen(s.name)).map(s => id + "." + s.name)
    val unused = Option.when(unreachable.nonEmpty)(
      "\nUNREACHABLE under offers | " + unreachable.mkString(", ")
    ).getOrElse("")
    graph.deadlock match
      case Some(report) => report.copy(text = report.text + unused)
      case None =>
        val solved = ranks(graph)
        solved.get(0) match
          case Some(bound) if any =>
            Population.check(
              graph,
              bound,
              proof.map(digest => table(graph, solved, digest)),
              unused
            )
          case Some(bound) =>
            val text = proof.fold(
              s"TERMINATES | ${graph.summary} | at most $bound accepted external events$unused"
            ): digest =>
              certificate(table(graph, solved, digest), bound)
            Report(0, text)
          case None =>
            val seen = mutable.LinkedHashMap.empty[Int, Reachable.Event]
            @scala.annotation.tailrec
            def cycle(state: Int): Int =
              if seen.contains(state) then state
              else
                val edge = graph.edges(state).filterNot(entry => solved.contains(entry.dest)).head
                seen.update(state, edge.input)
                cycle(edge.dest)
            val loop   = cycle(0)
            val output = graph.display(loop)
            val repeat =
              seen.iterator.dropWhile(_._1 != loop).map(x => output.label(x._2)).mkString(" -> ")
            Report(
              1,
              s"V407 POSSIBLE LIVELOCK | ${graph.summary}\n${graph.witness(loop)}\nRepeat: $repeat$unused"
            )

  private def table(
      graph: Reachable,
      rank: Map[Int, Int],
      digest: String
  ): String =
    val rows = graph.nodes.indices.iterator.map: state =>
      val done       = if graph.finished(state) then "True" else "False"
      val successors = graph.edges(state).map(_.dest).mkString("[", ", ", "]")
      s"(${rank(state)}, $done, $successors)"
    val table = rows.mkString("[", ",\n     ", "]")
    raw"""definition input_scope :: string where "input_scope = ''${graph.flow.scope}''"
      |definition flow_sha256 :: string where "flow_sha256 = ''$digest''"
      |definition case_count :: nat where "case_count = ${graph.count}"
      |definition reachable :: flow_table where
      |  "reachable =
      |    $table"
      |
      |lemma certified: "table_ok reachable"
      |  by (simp add: reachable_def table_ok_def)""".stripMargin

  private def certificate(model: String, bound: Int): String =
    raw"""theory Vow_Certificate
      |  imports Flow
      |begin
      |
      |$model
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

  private def ranks(graph: Reachable): Map[Int, Int] =
    val count = graph.edges.map(_.size).toArray
    val rank  = mutable.Map.empty[Int, Int]
    val ready = mutable.Queue.empty[Int]
    graph.edges.indices.foreach: state =>
      if count(state) == 0 then
        rank.update(state, 0)
        ready.enqueue(state)
    while ready.nonEmpty do
      val done = ready.dequeue()
      graph.parents(done).foreach: parent =>
        count(parent) -= 1
        if count(parent) == 0 then
          rank.update(parent, 1 + graph.edges(parent).map(step => rank(step.dest)).max)
          ready.enqueue(parent)
    rank.toMap
