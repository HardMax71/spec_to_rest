package vow

import vow.Explore.Report

private[vow] object Population:
  def check(graph: Reachable, bound: Int, proof: Option[String], unused: String): Report =
    val resources = graph.flow.capacities
    val usage     = graph.nodes.map(n => resources.map(_.usage(n.cases.head)))
    val releases = graph.nodes.indices.forall: i =>
      usage(i).forall(_ == 0) || graph.edges(i).exists: edge =>
        usage(edge.dest).lazyZip(usage(i)).forall(_ <= _)

    def complete(reason: String): Report =
      val text =
        s"TERMINATES | ${graph.flow.name.text} | any finite number of cases | ${graph.flow.scope}"
      Report(0, s"$text | at most $bound accepted external events per case | $reason$unused")

    if releases then
      val reason = if resources.isEmpty then "independent cases"
      else "every holder can advance without acquiring more"
      proof.fold(complete(reason)): model =>
        Report(0, certificate(model, bound, resources.map(_.size), usage))
    else
      // Delete all nonholders from a stuck run. Each retained step only gets easier,
      // and the final occupancy is unchanged, so at most sum(capacities) cases suffice.
      val cutoff = resources.map(_.size.toLong).sum
      @scala.annotation.tailrec
      def search(n: Int, remaining: Int): Report =
        if n.toLong > cutoff then
          if proof.isDefined then
            Report(3, "V408 This result needs a population cutoff. Re-run without --proof.")
          else complete(s"checked every population through $cutoff cases")
        else
          Reachable.build(graph.flow, n, remaining) match
            case Left(error) if error.status == 3 =>
              Report(3, s"V403 Population check exhausted --budget at $n of $cutoff cases.")
            case Left(error) => error
            case Right(pool) =>
              pool.deadlock match
                case Some(stuck) => stuck
                case None        => search(n + 1, pool.remaining)
      search(2, graph.remaining)

  private def certificate(
      model: String,
      bound: Int,
      caps: List[Int],
      usage: Vector[List[Int]]
  ): String =
    val limits = caps.mkString("[", ", ", "]")
    val rows   = usage.map(_.mkString("[", ", ", "]")).mkString("[", ", ", "]")
    raw"""theory Vow_Population
      |  imports Population
      |begin
      |
      |$model
      |
      |definition limits :: "nat list" where "limits = $limits"
      |definition usage :: "nat list list" where "usage = $rows"
      |
      |lemma resources: "resources_ok reachable limits usage"
      |  by (simp add: resources_ok_def reachable_def limits_def usage_def)
      |
      |theorem no_infinite_path:
      |  "\<not> (\<forall>n::nat. pool_step reachable limits usage (f n) (f (Suc n)))"
      |  by (rule pool_finite[OF certified])
      |
      |theorem completion:
      |  assumes "run_steps (pool_step reachable limits usage) (replicate k 0) n ys"
      |    and "\<not> (\<exists>zs. pool_step reachable limits usage ys zs)"
      |  shows "(\<forall>i \<in> set ys. graph_final reachable i) \<and> n \<le> k * $bound"
      |  using pool_completion[OF certified resources assms] by (simp add: reachable_def)
      |
      |end""".stripMargin
