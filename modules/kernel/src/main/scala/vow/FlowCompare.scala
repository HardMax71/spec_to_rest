package vow

import vow.Explore.Report
import vow.Flow.Message
import vow.Flow.State
import vow.InputDomain.Refinement

import scala.collection.mutable
import scala.util.boundary

private[vow] object FlowCompare:
  final private case class Answer(state: State, observed: String, cost: Int)

  final case class Comparison(report: Report, relation: Relation)
  final case class Pair(before: State, after: State, history: List[Message])
  final case class Relation(previous: Flow, current: Flow, rows: Vector[Pair], complete: Boolean)

  def apply(oldFlow: Flow, newFlow: Flow, budget: Int, all: Boolean): Report =
    migration(oldFlow, newFlow, budget, all, reconcile = false).fold(identity, _.report)

  def migration(
      oldFlow: Flow,
      newFlow: Flow,
      budget: Int,
      all: Boolean,
      reconcile: Boolean
  ): Either[Report, Comparison] = boundary:
    def stop(error: Report): Nothing =
      boundary.break(Left(error))

    val open = oldFlow.open.nonEmpty || newFlow.open.nonEmpty
    if open && !all then
      stop(Report(
        3,
        "V408 Cannot compare sampled inputs. Use closed offers in both flows or --all-inputs."
      ))
    if oldFlow.name.text != newFlow.name.text then
      stop(Report(1, s"V409 Flow name changed from ${oldFlow.name.text} to ${newFlow.name.text}."))
    if !reconcile then
      Requirements.change(oldFlow, newFlow).foreach(reason => stop(Report(1, "V409 " + reason)))
    def identical(old: Set[String], fresh: Set[String], label: String): Unit =
      if old != fresh then
        val removed = (old -- fresh).toList.sorted.map("Removed: " + _)
        val added   = (fresh -- old).toList.sorted.map("Added: " + _)
        stop(Report(1, (s"V409 $label changed." :: (removed ++ added)).mkString("\n")))
    identical(oldFlow.contracts, newFlow.contracts, "Public contract or protected participant")
    def inlets(flow: Flow): Set[String] =
      flow.open.map(_.label)
    identical(inlets(oldFlow), inlets(newFlow), "Open inputs")
    val domain = new InputDomain(List(oldFlow, newFlow))
    def run(
        clock: Option[Timeline],
        remainingBudget: Int
    ): Either[Report, Refinement[Comparison]] =
      val (prior, candidate) = if open then
        (
          domain.expand(oldFlow, remainingBudget, clock).fold(stop, identity),
          domain.expand(newFlow, remainingBudget, clock).fold(stop, identity)
        )
      else (oldFlow, newFlow)
      def index(flow: Flow): Map[String, Message] =
        flow.offers.iterator.map(m => flow.render(m, flow.keys) -> m).toMap
      val left  = index(prior)
      val right = index(candidate)
      identical(left.keySet, right.keySet, "Offers")
      val inputs  = left.keysIterator.toList.sorted
      val start   = Map.empty[String, Record] -> Map.empty[String, Record]
      val paths   = mutable.LinkedHashMap(start -> List.empty[String])
      val pending = mutable.Queue(start)
      @scala.annotation.tailrec
      def visit(limit: Int): Int =
        if pending.isEmpty then limit
        else
          val pair                            = pending.dequeue()
          val (previousState, candidateState) = pair
          val rest = inputs.foldLeft(limit): (remaining, input) =>
            def witness: String =
              (input :: paths(pair)).reverse.zipWithIndex.map((event, i) => s"  ${i + 1}. $event").mkString(
                "How to reproduce\n",
                "\n",
                ""
              )
            def advance(flow: Flow, state: State, message: Message, side: String): Answer =
              flow.step(state, message, remaining) match
                case Left(e) if e.code == "REJECT" => Answer(state, e.detail, e.cost)
                case Left(e) =>
                  val status = if e.code == "V403" then 3 else 1
                  stop(Report(status, s"${e.code} $side: ${e.detail}\n$witness"))
                case Right(step) =>
                  val work   = step.outgoing.map(flow.render(_, flow.keys))
                  val kept   = flow.evidence(step.state, flow.keys, !reconcile)
                  val status = if flow.finished(step.state) then "Finished" else "Still open"
                  val result =
                    (status :: (work.map("request " + _) ++ kept.map("keep " + _))).mkString(", ")
                  Answer(step.state, result, step.cost)
            val before = advance(prior, previousState, left(input), "Before")
            val after  = advance(candidate, candidateState, right(input), "After")
            if before.observed != after.observed then
              stop(Report(
                1,
                s"V409 Flow behavior changed.\n\n$witness\n\n  Before  ${before.observed}\n  After   ${after.observed}"
              ))
            val next = before.state -> after.state
            if !paths.contains(next) then
              paths.update(next, input :: paths(pair))
              pending.enqueue(next)
            remaining - math.max(before.cost, after.cost)
          visit(rest)
      val leftOver = visit(remainingBudget)
      val relation =
        val complete = !open && paths.size <= 256
        val rows = paths.iterator.take(if complete then paths.size else 32).zipWithIndex.map:
          case (((before, after), history), index) =>
            Pair(before, after, if index < 32 then history.reverse.map(left) else Nil)
        Relation(prior, candidate, rows.toVector, complete)
      val answer = Report(
        0,
        s"PASS  ${prior.name.text}\n\nThe two flows give the same observable results.\nCompared ${paths.size} reachable pairs of states across ${inputs.size} inputs.\n${prior.inputScope}"
      )
      if clock.forall(_.coversPairs(paths.keys)) then
        Right(Refinement.Complete(Comparison(answer, relation)))
      else Right(Refinement.Retry(leftOver))
    domain.refine(budget)(run)
