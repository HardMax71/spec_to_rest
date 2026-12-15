package vow

import vow.Explore.Report

import scala.collection.mutable

private[vow] object Countdown:
  private val span = BigInt(Long.MaxValue) + 1
  final private case class Move(to: Int, cost: BigInt)
  final private case class Measure(name: String, reverse: Boolean, last: Boolean) derives CanEqual:
    def tick(values: Vector[Long]): Option[Long] =
      val selected = if last then values.lastOption else values.headOption
      selected.map(x => if reverse then Long.MaxValue - x else x)

  private val measures = List(
    Measure("earliest", false, false),
    Measure("latest", false, true),
    Measure("remaining to latest", true, true),
    Measure("remaining to earliest", true, false)
  )

  // Kosaraju on the profile graph, sinks first. A later component may use a different clock.
  private def components(out: Vector[Vector[Int]]): Vector[Vector[Int]] =
    val in = Vector.fill(out.size)(Vector.newBuilder[Int])
    out.indices.foreach(i => out(i).foreach(j => in(j) += i))
    val seen = mutable.BitSet.empty
    def visit(root: Int, neighbors: Vector[Vector[Int]]): Vector[Int] =
      val pending = mutable.ArrayDeque(root -> false)
      val order   = Vector.newBuilder[Int]
      while pending.nonEmpty do
        val (i, leaving) = pending.removeLast()
        if leaving then order += i
        else if seen.add(i) then
          val _ = pending.append(i -> true)
          val _ = pending.appendAll(neighbors(i).iterator.map(_ -> false))
      order.result()
    val backwards = in.map(_.result())
    val order     = out.indices.toVector.flatMap(visit(_, backwards))
    seen.clear()
    order.reverseIterator.map(visit(_, out)).filter(_.nonEmpty).toVector

  final private case class Rank(
      base: Vector[BigInt],
      stride: Int,
      names: Vector[String],
      moves: Vector[Vector[Move]]
  )

  private def rank(graph: Reachable, groups: Vector[Int]): Option[Rank] =
    val times   = graph.nodes.map(n => Timeline.times(n.cases))
    val unique  = if times.forall(_.size < 2) then measures.filterNot(_.last) else measures
    val width   = groups.max + 1
    val members = groups.indices.toVector.groupBy(groups)
    val exits = Vector.tabulate(width): g =>
      members(g).flatMap(i => graph.edges(i).map(e => groups(e.dest))).distinct
    val parts  = components(exits)
    val work   = width + exits.iterator.map(_.size.toLong).sum
    val rounds = (graph.remaining.toLong / (work * unique.size * 2)).toInt
    // A strict change can pay for several intervening steps at the same time.
    List(1, width).distinct.iterator.flatMap: stride =>
      val base   = Array.fill(width)(BigInt(0))
      val choice = Array.fill(width)(unique.head)
      def moves(i: Int): Vector[Move] =
        val clock  = choice(groups(i))
        val before = clock.tick(times(i))
        graph.edges(i).map: edge =>
          val dest = groups(edge.dest)
          val cost = (before, clock.tick(times(edge.dest))) match
            case (_, None)                    => BigInt(1)
            case _ if choice(dest) != clock   => span
            case (Some(a), Some(b)) if a > b  => BigInt(0)
            case (Some(a), Some(b)) if a == b => BigInt(1)
            case _                            => span
          Move(dest, cost)
        .distinct
      val solved = parts.forall: part =>
        unique.exists: clock =>
          part.foreach: g =>
            choice(g) = clock
            base(g) = 0
          val edges = part.flatMap: g =>
            members(g).flatMap(moves).distinct.map(g -> _)
          @scala.annotation.tailrec
          def settle(left: Int): Boolean =
            if left <= 0 then false
            else
              val changed = edges.foldLeft(false):
                case (dirty, (g, m)) =>
                  val needed = base(m.to) + 1 + (m.cost - 1) * stride
                  if base(g) >= needed then dirty
                  else
                    base(g) = needed
                    true
              !changed || settle(left - 1)
          settle(rounds.min(part.size + 1))
      Option.when(solved):
        val names = groups.indices.toVector.map: i =>
          if times(i).isEmpty then "zero" else choice(groups(i)).name
        Rank(base.toVector, stride, names, groups.indices.toVector.map(moves))
      .filter: candidate =>
        candidate.moves.indices.forall: i =>
          candidate.moves(i).forall: m =>
            base(groups(i)) >= base(m.to) + 1 + (m.cost - 1) * stride
    .nextOption()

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
      rank(graph, groups).map { case Rank(base, stride, names, moves) =>
        val measure = names.filterNot(_ == "zero").distinct.mkString(", ")
        val bound   = base(groups.head)
        val scope =
          cases.fold("any finite number of cases")(n => if n == 1 then "1 case" else s"$n cases")
        val result = if temporal then "HOLDS" else "TERMINATES"
        val limit = cases.fold(s"$bound accepted external events per case")(n =>
          s"${bound * n} accepted external events"
        )
        val summary = s"$result | ${graph.flow.name.text} | $scope | ${graph.flow.scope}"
        val text = proof.fold(s"$summary | at most $limit | timestamp rank: $measure"): digest =>
          val name = if temporal then "Temporal"
          else if cases.isEmpty then "Population" else "Certificate"
          val rows = moves.indices.map: i =>
            val dest = moves(i).map(m => s"(${base(m.to)}, ${m.cost})").mkString("[", ", ", "]")
            val done = if graph.finished(i) then "True" else "False"
            s"(${base(groups(i))}, $done, $dest)"
          certificate(
            name,
            digest,
            names.map(n => s"''$n''").mkString("[", ", ", "]"),
            rows.mkString("[", ",\n     ", "]"),
            bound,
            stride
          )
        Report(0, text)
      }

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
      |definition measure_names :: "string list" where "measure_names = $measure"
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
