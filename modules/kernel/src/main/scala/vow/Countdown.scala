package vow

import vow.Explore.Report

private[vow] object Countdown:
  private val span = BigInt(Long.MaxValue) + 1
  final private case class Move(to: Int, cost: BigInt)
  final private case class Measure(name: String, reverse: Boolean, last: Boolean):
    def tick(values: Vector[Long]): Option[Long] =
      val selected = if last then values.lastOption else values.headOption
      selected.map(x => if reverse then Long.MaxValue - x else x)

  private val measures = List(
    Measure("earliest", false, false),
    Measure("latest", false, true),
    Measure("remaining to latest", true, true),
    Measure("remaining to earliest", true, false)
  )

  def check(
      graph: Reachable,
      groups: Vector[Int],
      cases: Option[Int],
      temporal: Boolean,
      proof: Option[String]
  ): Option[Report] =
    if graph.deadlock.isDefined || (cases != Some(1) && graph.flow.capacities.nonEmpty) ||
      cases.exists(n => n < 1 || n > graph.remaining)
    then None
    else
      val times  = graph.nodes.map(n => Timeline.times(n.cases))
      val unique = if times.forall(_.size < 2) then measures.filterNot(_.last) else measures
      val width  = groups.max + 1
      unique.iterator.flatMap: measure =>
        val ticks = times.map(measure.tick)
        val moves = graph.edges.zipWithIndex.map: (edges, i) =>
          edges.map: edge =>
            val cost = (ticks(i), ticks(edge.dest)) match
              case (_, None)                    => BigInt(1)
              case (Some(a), Some(b)) if a > b  => BigInt(0)
              case (Some(a), Some(b)) if a == b => BigInt(1)
              case _                            => span
            Move(groups(edge.dest), cost)
          .distinct
        val edges = moves.indices.flatMap(i => moves(i).map(groups(i) -> _)).distinct
        // One strict change can pay for several intervening steps at the same time.
        val rounds =
          (graph.remaining.toLong / ((edges.size.toLong + width) * unique.size * 2)).toInt.min(
            width
          )
        @scala.annotation.tailrec
        def solve(base: Vector[BigInt], left: Int, stride: Int): Option[Vector[BigInt]] =
          if left <= 0 then None
          else
            val next = base.toArray
            edges.foreach: (i, m) =>
              next(i) = next(i).max(base(m.to) + 1 + (m.cost - 1) * stride)
            val updated = next.toVector
            if updated == base then Some(base) else solve(updated, left - 1, stride)
        List(1, width).distinct.iterator.flatMap: stride =>
          solve(Vector.fill(width)(BigInt(0)), rounds, stride).map(base => (base, stride))
        .map: (base, stride) =>
          val bound = base(groups.head)
          val scope =
            cases.fold("any finite number of cases")(n => if n == 1 then "1 case" else s"$n cases")
          val result = if temporal then "HOLDS" else "TERMINATES"
          val limit = cases.fold(s"$bound accepted external events per case")(n =>
            s"${bound * n} accepted external events"
          )
          val summary = s"$result | ${graph.flow.name.text} | $scope | ${graph.flow.scope}"
          val text = proof.fold(s"$summary | at most $limit | timestamp rank: ${measure.name}"):
            digest =>
              val name = if temporal then "Temporal"
              else if cases.isEmpty then "Population" else "Certificate"
              val rows = moves.indices.map: i =>
                val dest = moves(i).map(m => s"(${base(m.to)}, ${m.cost})").mkString("[", ", ", "]")
                val done = if graph.finished(i) then "True" else "False"
                s"(${base(groups(i))}, $done, $dest)"
              certificate(
                name,
                digest,
                measure.name,
                rows.mkString("[", ",\n     ", "]"),
                bound,
                stride
              )
          Report(0, text)
      .nextOption()

  private def certificate(
      name: String,
      digest: String,
      measure: String,
      table: String,
      bound: BigInt,
      stride: Int
  ): String =
    raw"""theory Vow_$name
      |  imports Countdown
      |begin
      |
      |definition flow_sha256 :: string where "flow_sha256 = ''$digest''"
      |definition measure_name :: string where "measure_name = ''$measure''"
      |definition rows :: countdown_table where "rows =
      |    $table"
      |
      |lemma certified: "countdown_ok rows $bound $stride"
      |  by (simp add: countdown_ok_def rows_def)
      |
      |theorem no_infinite_path:
      |  "\<not> (\<forall>n::nat. countdown_step rows (f n) (f (Suc n)))"
      |  by (rule countdown_finite[OF certified])
      |
      |theorem completion:
      |  assumes "run_steps (countdown_step rows) (replicate k (0,0)) n ys"
      |    and "\<forall>y \<in> set ys. halted rows y"
      |  shows "(\<forall>y \<in> set ys. complete rows y) \<and> n \<le> k * $bound"
      |  by (rule countdown_completion[OF certified assms])
      |
      |end""".stripMargin
