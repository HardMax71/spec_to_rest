package vow

import cats.syntax.all.*
import vow.Explore.Report
import vow.isabelle.DecisionCore as Core

import scala.collection.mutable
import scala.util.boundary

private[vow] object Temporal:
  enum Property derives CanEqual:
    case True, Deadlock
    case Finished(index: Option[Int])
    case At(index: Int, actor: String, state: String)
    case Not(child: Property)
    case Both(left: Property, right: Property)
    case Next(every: Boolean, child: Property)
    case Until(every: Boolean, before: Property, goal: Property)

  import Property.At
  import Property.Both
  import Property.Deadlock
  import Property.Finished
  import Property.Next
  import Property.Not
  import Property.True
  import Property.Until

  def meaning(formula: Source.Formula): Option[String] =
    def states(term: Source.Formula): Option[List[String]] =
      (term.name.text, term.children) match
        case ("and", List(a, b)) => (states(a), states(b)).mapN(_ ++ _)
        case (label, Nil) if label.contains('.') =>
          Some(List(term.index.fold(label)(i => s"case ${i.text}  $label")))
        case _ => None
    (formula.name.text, formula.children) match
      case ("AG", List(rule)) =>
        val forbidden = (rule.name.text, rule.children) match
          case ("implies", List(a, b)) if b.name.text == "not" =>
            (states(a), b.children.headOption.flatMap(states)).mapN(_ ++ _)
          case ("not", List(child)) => states(child)
          case _                    => None
        forbidden.map:
          case single :: Nil => s"The flow must never reach $single."
          case group         => group.mkString("These states must never occur together\n  ", "\n  ", "")
      case ("AF", List(goal)) if goal.name.text == "finished" && goal.index.isEmpty =>
        Some("Every path of accepted events must reach completion.")
      case ("EF", List(goal)) if goal.name.text == "finished" && goal.index.isEmpty =>
        Some("At least one path of accepted events must reach completion.")
      case _ => None

  def apply(
      flow: Flow,
      cases: Int,
      budget: Int,
      source: Source.Formula,
      digest: Option[String],
      all: Boolean,
      withTlc: Boolean = false
  ): Either[List[Problem], Report | Tla.Job] =
    def resolve(term: Source.Formula): Either[Problem, Property] =
      val label = term.name.text
      def problem(message: String): Problem =
        term.name.error("V412", message)
      def atom: Either[Problem, Property] =
        term.index.traverse: n =>
          n.text.toIntOption.filter(i => i >= 1 && i <= cases).map(_ - 1)
            .toRight(n.error("V412", s"Case index must be between 1 and $cases."))
        .flatMap: index =>
          if label == "finished" then Right(Finished(index))
          else if label == "deadlock" then
            Either.cond(index.isEmpty, Deadlock, problem("Deadlock applies to the whole pool."))
          else
            val parts = label.split('.')
            val actor = parts.head
            val state = parts.last
            for
              participant <- flow.actors.get(actor).toRight(problem(s"Unknown participant $actor."))
              _ <- Either.cond(
                     participant.plan.schema.states.exists(_.name == state),
                     (),
                     problem(s"Unknown state $label.")
                   )
              id <- index.orElse(Option.when(cases == 1)(0)).toRight(problem(
                      s"Choose a case, for example $label[1]."
                    ))
            yield At(id, actor, state)
      term.children.traverse(resolve).flatMap:
        case Nil => atom
        case List(a) => label match
            case "not"       => Right(Not(a))
            case "AX" | "EX" => Right(Next(label == "AX", a))
            case "AF" | "EF" => Right(Until(label == "AF", True, a))
            case "AG" | "EG" => Right(Not(Until(label == "EG", True, Not(a))))
            case _           => Left(problem("Use AX, EX, AF, EF, AG or EG with one argument."))
        case List(a, b) => label match
            case "and"       => Right(Both(a, b))
            case "or"        => Right(Not(Both(Not(a), Not(b))))
            case "implies"   => Right(Not(Both(a, Not(b))))
            case "AU" | "EU" => Right(Until(label == "AU", a, b))
            case _           => Left(problem("Use AU or EU with two arguments."))
        case _ => Left(problem("Unexpected argument count."))
    resolve(source).leftMap(List(_)).map: property =>
      def evaluateGraph(graph: Reachable): Report = boundary:
        new Checker(graph).check(property, budget, digest)
      def analyze(closed: Flow): Report | Tla.Job =
        if closed.open.nonEmpty then
          Report(3, "V408 Temporal verification requires closed offers or --all-inputs.")
        else
          lazy val single = Reachable.build(closed, 1, budget)
          def local(): Report =
            val product = if cases == 1 then single else Reachable.build(closed, cases, budget)
            product.fold(identity, evaluateGraph)
          if !withTlc || cases < 1 || cases > budget then local()
          else
            Tla.compile(property, cases, single.toOption) match
              case None        => local()
              case Some(model) => Tla.Job(model, closed, cases, digest.nonEmpty, budget, local)
      def shortcut(graph: Reachable, groups: Vector[Int]): Option[Report] =
        lazy val result = evaluateGraph(graph)
        property match
          case Until(true, True, Finished(None)) =>
            if cases == 1 && result.status != 0 then Some(result)
            else Countdown.check(graph, groups, Some(cases), true, digest)
          case Not(Until(false, True, Not(Until(false, True, Finished(None))))) if cases == 1 =>
            recovery(graph, groups, result)
          case Until(false, True, goal) if cases == 1 && observation(goal) =>
            Some(result)
          case Not(Until(false, True, goal)) if cases == 1 && observation(goal) =>
            Some(result)
          case _ => None
      InputDomain.analyze(flow, all, budget)(shortcut)(analyze)

  private def recovery(graph: Reachable, groups: Vector[Int], result: Report): Option[Report] =
    // A group can always reach completion if each representative has a way into
    // an already solved group. For impossibility, even one such move counts.
    val members = groups.indices.groupBy(groups)
    def backwards(every: Boolean): Set[Int] =
      val remaining = Array.tabulate(members.size)(id => if every then members(id).size else 1)
      val reached   = mutable.Set.empty[Int]
      val pending   = mutable.Queue.empty[Int]
      def mark(i: Int): Unit =
        val id = groups(i)
        if remaining(id) > 0 && reached.add(i) then
          remaining(id) -= 1
          if remaining(id) == 0 then pending.enqueue(id)
      groups.indices.filter(graph.finished).foreach(mark)
      while pending.nonEmpty do
        members(pending.dequeue()).foreach(i => graph.parents(i).foreach(mark))
      remaining.indices.filter(i => remaining(i) == 0).toSet

    if result.status == 0 then
      Option.when(backwards(true).size == members.size)(result)
    else if result.status == 1 then
      val possible = backwards(false)
      groups.indices.find(i =>
        !possible(groups(i)) || (!graph.finished(i) && graph.edges(i).isEmpty)
      ).map: i =>
        Report(
          1,
          s"V413  ${graph.flow.name.text} cannot finish from this state.\n\n${graph.display(i).trace(graph.nodes(i).path)}"
        )
    else Some(result)

  def observation(property: Property): Boolean =
    property match
      case Not(p)                      => observation(p)
      case Both(a, b)                  => observation(a) && observation(b)
      case Next(_, _) | Until(_, _, _) => false
      case _                           => true

  final private class Checker(graph: Reachable)(using boundary.Label[Report]):
    private val all     = graph.nodes.indices.toSet
    private val cache   = mutable.Map.empty[Property, Set[Int]]
    private val choices = mutable.Map.empty[(Property, Int), Reachable.Edge]

    private def evaluate(term: Property): Set[Int] =
      cache.getOrElseUpdate(
        term,
        term match
          case True     => all
          case Deadlock => all.filter(i => graph.edges(i).isEmpty && !graph.finished(i))
          case Finished(index) => all.filter(i =>
              index.fold(graph.finished(i))(j => graph.flow.finished(graph.nodes(i).cases(j)))
            )
          case At(index, actor, state) =>
            all.filter(i => graph.nodes(i).cases(index).get(actor).exists(_.shape.name == state))
          case Not(child)        => all -- evaluate(child)
          case Both(left, right) => evaluate(left).intersect(evaluate(right))
          case Next(every, child) =>
            val goal = evaluate(child)
            all.filter: i =>
              val votes = graph.edges(i).iterator.map(edge => goal(edge.dest)).toList
              Core.next_vote(every, goal(i), votes)
          case Until(every, before, goal) => until(term, every, evaluate(before), evaluate(goal))
      )

    private def until(term: Property, every: Boolean, guard: Set[Int], goal: Set[Int]): Set[Int] =
      val ranks = mutable.Map.from(goal.iterator.map(i => i -> BigInt(0)))
      val queue = mutable.Queue.from(goal.toList.sorted)
      val left  = graph.edges.map(_.size).toArray
      while queue.nonEmpty do
        val current = queue.dequeue()
        graph.parents(current).foreach: i =>
          if guard(i) && !ranks.contains(i) then
            left(i) -= 1
            if !every || left(i) == 0 then
              ranks.update(i, ranks(current) + 1)
              queue.enqueue(i)
              if !every then
                graph.edges(i).find(_.dest == current).foreach(e => choices.update((term, i), e))
      // Check both the proposed paths and the complement. This also rejects
      // circular justifications where every state points to the next one.
      val valid = graph.nodes.indices.forall: node =>
        val children = graph.edges(node).iterator.map(edge => ranks.get(edge.dest)).toList
        Core.rank_ok(every, guard(node), goal(node), ranks.get(node), children)
      if !valid then
        boundary.break(Report(3, "V403  Could not verify the paths for this temporal property."))
      ranks.keySet.toSet

    private def certificate(root: Property, digest: String): String =
      def flag(value: Boolean): String =
        if value then "True" else "False"
      def encode(term: Property): String =
        term match
          case True                => "(Label ''true'')"
          case Deadlock            => "(Label ''deadlock'')"
          case Finished(None)      => "(Label ''finished'')"
          case Finished(Some(i))   => s"(Label ''finished[${i + 1}]'')"
          case At(i, actor, state) => s"(Label ''$actor.$state[${i + 1}]'')"
          case Not(child)          => s"(Neg ${encode(child)})"
          case Both(a, b)          => s"(Both ${encode(a)} ${encode(b)})"
          case Next(every, child)  => s"(NextStep ${flag(every)} ${encode(child)})"
          case Until(every, a, b)  => s"(StrongUntil ${flag(every)} ${encode(a)} ${encode(b)})"
      val rows = graph.nodes.indices.iterator.map: i =>
        val dest = graph.edges(i).map(_.dest).mkString("[", ", ", "]")
        val labels = graph.nodes(i).cases.zipWithIndex.flatMap: (state, n) =>
          val active = state.toList.sortBy((actor, _) => actor).map: (id, value) =>
            s"$id.${value.shape.name}[${n + 1}]"
          active ++ Option.when(graph.flow.finished(state))(s"finished[${n + 1}]")
        val terminal =
          Option.when(graph.edges(i).isEmpty)(if graph.finished(i) then "finished" else "deadlock")
        val text =
          ("true" :: (terminal.toList ++ labels)).map(x => s"''$x''").mkString("[", ", ", "]")
        s"($dest, $text)"
      val table  = rows.mkString("[", ",\n     ", "]")
      val answer = evaluate(root).toList.sorted.mkString("[", ", ", "]")
      raw"""theory Vow_Temporal
        |  imports Temporal
        |begin
        |
        |definition flow_sha256 :: string where "flow_sha256 = ''$digest''"
        |definition input_scope :: string where "input_scope = ''${graph.flow.scope}''"
        |definition case_count :: nat where "case_count = ${graph.count}"
        |definition network :: model where
        |  "network =
        |    $table"
        |definition query :: formula where
        |  "query = ${encode(root)}"
        |
        |lemma result: "checked network query = Some $answer"
        |  by code_simp
        |
        |theorem holds: "0 \<in> meaning network query"
        |  by (subst checked_sound[OF result, symmetric]) simp
        |
        |end""".stripMargin

    def check(root: Property, budget: Int, digest: Option[String]): Report =
      def size(term: Property): Long =
        term match
          case Not(child)     => 1L + size(child)
          case Next(_, child) => 1L + size(child)
          case Both(a, b)     => 1L + size(a) + size(b)
          case Until(_, a, b) => 1L + size(a) + size(b)
          case _              => 1L
      val work = graph.nodes.size.toLong + graph.edges.iterator.map(_.size.toLong).sum
      if work * size(root) > budget.toLong then
        Report(3, "V403 Temporal analysis exceeds --budget.")
      else
        val holds = evaluate(root)(0)
        digest.filter(_ => holds) match
          case Some(hash) => Report(0, certificate(root, hash))
          case None =>
            val title = if holds then s"PASS  ${graph.flow.name.text}\n\nThe property holds."
            else s"V413  ${graph.flow.name.text} failed this check."
            val example = explain(root, 0, Nil).fold("")("\n\n" + _)
            Report(if holds then 0 else 1, s"$title$example\n\n${graph.coverage}")

    private def explain(term: Property, node: Int, path: List[Reachable.Event]): Option[String] =
      val yes = evaluate(term)(node)
      term match
        case Not(child)         => explain(child, node, path)
        case Both(a, b) if !yes => explain(if evaluate(a)(node) then b else a, node, path)
        case Both(a, b)         => explain(b, node, path).orElse(explain(a, node, path))
        case Next(every, child) if yes != every =>
          graph.edges(node).find(e => evaluate(child)(e.dest) == yes)
            .map: e =>
              val display = graph.display(e.dest)
              display.trace(e.input :: path)
        case Until(every, before, goal) if yes != every =>
          val seen = mutable.LinkedHashMap.empty[Int, Reachable.Event]
          @scala.annotation.tailrec
          def walk(i: Int): String =
            if seen.contains(i) then
              val display        = graph.display(i)
              val start          = seen.keysIterator.indexOf(i)
              val (prefix, loop) = seen.valuesIterator.toList.splitAt(start)
              display.trace(prefix.reverse ::: path) + "\n\nRepeat these events\n" +
                display.steps(loop)
            else
              val step = if !every then choices.get((term, i))
              else if !evaluate(before)(i) then None
              else graph.edges(i).find(e => !evaluate(term)(e.dest))
              step match
                case Some(edge) =>
                  seen.update(i, edge.input)
                  walk(edge.dest)
                case None =>
                  val display = graph.display(i)
                  val history = seen.valuesIterator.toList.reverse ::: path
                  if yes then explain(goal, i, history).getOrElse(display.trace(history))
                  else
                    val reason = if graph.edges(i).isEmpty then
                      "The flow stopped before reaching the required state."
                    else "The required condition stopped holding before the goal was reached."
                    display.trace(history) + "\n\n" + reason
          Some(walk(node))
        case _ => None
