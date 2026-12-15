package vow

import vow.Explore.Report
import vow.Flow.Message
import vow.Flow.State

import scala.collection.mutable
import scala.util.boundary
import scala.util.boundary.break

private[vow] object FlowCompare:
  final private case class Answer(state: State, observed: String, cost: Int)

  def apply(prior: Flow, candidate: Flow, budget: Int): Report = boundary:
    if prior.open.nonEmpty || candidate.open.nonEmpty then
      break(Report(3, "V408 Cannot compare sampled inputs. Use closed offers in both flows."))
    if prior.name.text != candidate.name.text then
      break(Report(1, s"V409 Flow name changed from ${prior.name.text} to ${candidate.name.text}."))
    def identical(old: Set[String], fresh: Set[String], label: String): Unit =
      if old != fresh then
        val removed = (old -- fresh).toList.sorted.map("Removed: " + _)
        val added   = (fresh -- old).toList.sorted.map("Added: " + _)
        break(Report(1, (s"V409 $label changed." :: (removed ++ added)).mkString("\n")))
    identical(prior.contracts, candidate.contracts, "Public contract or protected participant")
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
    def visit(limit: Int): Unit =
      if pending.nonEmpty then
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
    visit(budget)
    Report(
      0,
      s"PRESERVED | ${prior.name.text} | ${paths.size} reachable pairs | ${inputs.size} offers | closed inputs"
    )
