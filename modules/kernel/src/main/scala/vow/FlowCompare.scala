package vow

import vow.Explore.Report
import vow.Flow.Message
import vow.Flow.State

import scala.collection.mutable
import scala.util.boundary
import scala.util.boundary.break

private[vow] object FlowCompare:
  final private case class Answer(state: State, observed: String, cost: Int)

  def apply(oldFlow: Flow, newFlow: Flow, budget: Int, all: Boolean): Report = boundary:
    val open = oldFlow.open.nonEmpty || newFlow.open.nonEmpty
    if open && !all then
      break(Report(
        3,
        "V408 Cannot compare sampled inputs. Use closed offers in both flows or --all-inputs."
      ))
    if oldFlow.name.text != newFlow.name.text then
      break(Report(1, s"V409 Flow name changed from ${oldFlow.name.text} to ${newFlow.name.text}."))
    Requirements.change(oldFlow, newFlow).foreach(reason => break(Report(1, "V409 " + reason)))
    def identical(old: Set[String], fresh: Set[String], label: String): Unit =
      if old != fresh then
        val removed = (old -- fresh).toList.sorted.map("Removed: " + _)
        val added   = (fresh -- old).toList.sorted.map("Added: " + _)
        break(Report(1, (s"V409 $label changed." :: (removed ++ added)).mkString("\n")))
    identical(oldFlow.contracts, newFlow.contracts, "Public contract or protected participant")
    def inlets(flow: Flow): Set[String] =
      flow.open.map((id, shape) => id + "." + shape.name)
    identical(inlets(oldFlow), inlets(newFlow), "Open inputs")
    val domain = new InputDomain(List(oldFlow, newFlow))
    def run(clock: Option[Timeline], remainingBudget: Int): Either[Report, (Report, Int, Boolean)] =
      val (prior, candidate) = if open then
        (
          domain.expand(oldFlow, remainingBudget, clock).fold(e => break(e), identity),
          domain.expand(newFlow, remainingBudget, clock).fold(e => break(e), identity)
        )
      else (oldFlow, newFlow)
      def index(flow: Flow): Map[String, Message] =
        flow.offers.iterator.map(m => flow.render(m, flow.keys) -> m).toMap
      val left  = index(prior)
      val right = index(candidate)
      identical(left.keySet, right.keySet, "Offers")
      val inputs  = left.keysIterator.toList.sorted
      val start   = Map.empty[String, Record] -> Map.empty[String, Record]
      val paths   = mutable.Map(start -> List.empty[String])
      val pending = mutable.Queue(start)
      @scala.annotation.tailrec
      def visit(limit: Int): Int =
        if pending.isEmpty then limit
        else
          val pair = pending.dequeue()
          val rest = inputs.foldLeft(limit): (remaining, input) =>
            def witness: String =
              (input :: paths(pair)).reverse.mkString("Path: ", " -> ", "")
            def advance(flow: Flow, state: State, message: Message, side: String): Answer =
              flow.step(state, message, remaining) match
                case Left(e) if e.code == "REJECT" => Answer(state, e.detail, e.cost)
                case Left(e) =>
                  val status = if e.code == "V403" then 3 else 1
                  break(Report(status, s"${e.code} $side: ${e.detail}\n$witness"))
                case Right(step) =>
                  val work   = step.outgoing.map(flow.render(_, flow.keys))
                  val kept   = flow.evidence(step.state, flow.keys)
                  val status = if flow.finished(step.state) then "FINISHED" else "OPEN"
                  val result =
                    (status :: (work.map("emit " + _) ++ kept.map("keep " + _))).mkString(" | ")
                  Answer(step.state, result, step.cost)
            val before = advance(prior, pair._1, left(input), "Before")
            val after  = advance(candidate, pair._2, right(input), "After")
            if before.observed != after.observed then
              break(Report(
                1,
                s"V409 Flow behavior changed.\n$witness\nBefore: ${before.observed}\nAfter:  ${after.observed}"
              ))
            val next = before.state -> after.state
            if !paths.contains(next) then
              paths.update(next, input :: paths(pair))
              pending.enqueue(next)
            remaining - math.max(before.cost, after.cost)
          visit(rest)
      val leftOver = visit(remainingBudget)
      val answer = Report(
        0,
        s"PRESERVED | ${prior.name.text} | ${paths.size} reachable pairs | ${inputs.size} offers | ${prior.scope}"
      )
      Right((answer, leftOver, clock.forall(_.coversPairs(paths.keys))))
    domain.refine(budget)(run).fold(identity, identity)
