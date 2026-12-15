package vow

import scala.collection.mutable

private[vow] object Explore:
  final case class Report(status: Int, text: String):
    def render: String =
      status match
        case 1 => s"ERROR $text"
        case 3 => s"INCONCLUSIVE $text"
        case _ => text

  def apply(
      flow: Flow,
      budget: Int,
      proof: Option[String],
      cases: Option[Int],
      all: Boolean
  ): Report =
    InputDomain.analyze(flow, all, budget)((graph, groups) =>
      if cases == Some(1) && (graph.deadlock.isDefined || !graph.ranks.contains(0))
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
    val result = analyzeGraph(graph, proof, any)
    if unreachable.isEmpty || (proof.nonEmpty && result.status == 0) || result.status == 3 then
      result
    else
      val names = unreachable.mkString(", ")
      result.copy(text = result.text + s"\n\nStates never reached with these inputs\n  $names")

  private def analyzeGraph(graph: Reachable, proof: Option[String], any: Boolean): Report =
    graph.deadlock match
      case Some(report) => report
      case None =>
        val solved = graph.ranks
        solved.get(0) match
          case Some(bound) if any =>
            Population.check(
              graph,
              bound,
              proof.map(digest => table(graph, solved, digest))
            )
          case Some(bound) =>
            proof.fold(graph.complete(bound, any = false)): digest =>
              Report(0, certificate(table(graph, solved, digest), bound))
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
            val events = seen.iterator.dropWhile(_._1 != loop).map(_._2).toList
            Report(
              1,
              s"V407  ${graph.flow.name.text} can keep running forever.\n\n" +
                output.trace(graph.nodes(loop).path) + "\n\nRepeat these events\n" + output.steps(
                  events
                ) +
                "\n\n" + graph.coverage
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
