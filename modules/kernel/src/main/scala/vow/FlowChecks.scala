package vow

import vow.Flow.Message
import vow.Flow.State
import vow.ScalaTarget.Module

import scala.collection.mutable

final private[vow] class FlowChecks(flow: Flow, name: String, digest: String):
  private val suite = new ScalaChecks.Suite(flow.actors.values.head.plan, name)
  private val inputs = flow.offers ++ flow.open.toList.sortBy((id, s) => (id, s.name)).flatMap:
    (id, shape) =>
      val plan  = flow.actors(id).plan
      val space = new Examples.Space(Route(None, shape), plan.schema, Examples.pivots(plan))
      space.cells.take(4).map(cell => Message(id, cell.input))

  private val width =
    inputs.flatMap(_.data.values.collect { case Scalar.Key(i) => i + 1 }).maxOption.getOrElse(0)
  private val keys = flow.keys ++ Iterator.from(0).map(i => s"@Sample$i").filterNot(flow.keys.toSet)
    .take((width - flow.keys.size).max(0))

  private def record(actor: String, group: String, data: Record): String =
    val source = flow.actors(actor).plan
    val owner  = "P_" + actor
    new suite.Data(source, owner, "F." + owner, keys).record(group, data)

  private def state(current: State): String =
    val fields = current.toList.sortBy(_._1).map: (id, value) =>
      s"s_$id = Some(${record(id, "State", value)})"
    fields.mkString("F.State(", ", ", ")")

  private def example(
      before: State,
      message: Message,
      prefix: List[Int],
      outcome: Either[Flow.Failure, Flow.Step]
  ): String =
    val step    = outcome.toOption
    val failure = outcome.left.toOption.fold("None")(e => s"""Some("${e.code}")""")
    val id      = message.actor
    val event   = s"F.Event.To_$id(${record(id, "Event", message.data)})"
    val result = step.fold("None"): out =>
      val resources = flow.capacities.map: c =>
        s"""F.Resource("${c.name}", ${c.size}, ${c.usage(before)}, ${c.usage(out.state)})"""
      val work = out.outgoing.map: m =>
        s"F.Request.From_${m.actor}(${record(m.actor, "Request", m.data)})"
      s"Some(F.Transition(${state(out.state)}, List(${resources.mkString(", ")}), List(${work.mkString(", ")})))"
    val duties = step.toList.flatMap(_.state.toList.sortBy(_._1)).flatMap: (who, saved) =>
      flow.actors(who).plan.projections.flatMap(_.open(saved)).map: duty =>
        s"F.Commitment.By_$who(${record(who, "Commitment", duty)})"
    s"Sample(List(${prefix.reverse.mkString(", ")}), ${state(before)}, $event, $result, List(${duties.mkString(", ")}), $failure, ${step.exists(s => flow.finished(s.state))})"

  private def samples(budget: Int): Vector[String] =
    val start    = Map.empty[String, Record]
    val seen     = mutable.Set(start)
    val queue    = mutable.Queue(start -> List.empty[Int])
    val rows     = mutable.ArrayBuffer.empty[String]
    val messages = inputs.distinct
    @scala.annotation.tailrec
    def visit(remaining: Int): Vector[String] =
      if queue.isEmpty || remaining <= 0 || rows.size >= 128 then rows.toVector
      else
        val (current, prefix) = queue.dequeue()
        val left = messages.take(128 - rows.size).foldLeft(remaining): (limit, message) =>
          if limit <= 0 then limit
          else
            flow.step(current, message, limit) match
              case Right(step) =>
                if seen.add(step.state) then
                  val _ = queue.enqueue(step.state -> (rows.size :: prefix))
                val _ = rows += example(current, message, prefix, Right(step))
                limit - step.cost
              case Left(error) =>
                if error.code != "V403" then
                  val _ = rows += example(current, message, prefix, Left(error))
                limit - error.cost
        visit(left)
    visit(budget)

  def emit(budget: Int): Module =
    val data = samples(budget)
    val batches = data.grouped(12).zipWithIndex.map: (batch, index) =>
      s"  private def batch$index: Vector[Sample] =\n    Vector(\n      " + batch.mkString(
        ",\n      "
      ) + "\n    )"
    .toVector
    val rows   = ("Vector.empty[Sample]" +: batches.indices.map(i => s"batch$i")).mkString(" ++ ")
    val checks = name + "Checks"
    val program = s"""package vow.generated.flows
      |
      |object $checks:
      |  import _root_.vow.generated.flows.$name as F
      |
      |  private final case class Sample(prefix: List[Int], state: F.State, event: F.Event,
      |      expected: Option[F.Transition], duties: List[F.Commitment], failure: Option[String], done: Boolean)
      |
      |${suite.constants}
      |
      |${batches.mkString("\n\n")}
      |
      |  private lazy val samples = $rows
      |
      |  def main(args: Array[String]): Unit =
      |    verify()
      |    println("OK $name | ${data.size} transition samples | host not exercised")
      |
      |  def verify(): Unit =
      |    if F.model != "$digest" then sys.error("Rebuild the flow and its checks together")
      |    if samples.isEmpty then sys.error("No transition samples. Increase the analysis budget.")
      |    samples.foreach: sample =>
      |      val result = F.decide(sample.state, sample.event, $budget)
      |      if result.toOption != sample.expected || result.toOption.toList.flatMap(_.commitments) != sample.duties ||
      |          result.left.toOption.map(_.code) != sample.failure || result.exists(t => F.finished(t.next)) != sample.done then
      |        sys.error(s"Unexpected transition for $${sample.state} / $${sample.event}: $$result")
      |
      |$hostChecks
      |""".stripMargin
    Module(checks + ".scala", program)

  private def hostChecks: String =
    """  enum Result derives CanEqual:
      |    case Accepted, Duplicate, Refused
      |
      |  final case class Post(key: String, id: String, revision: Long, input: F.Event) derives CanEqual
      |  final case class Work(id: String, ordinal: Int, request: F.Request) derives CanEqual
      |  final case class View(revision: Long, state: F.State, work: List[Work]) derives CanEqual
      |
      |  trait Probe:
      |    def submit(post: Post): Result
      |    def race(a: Post, b: Post): (Result, Result)
      |    def loseReply(post: Post): Unit
      |    def read(key: String): View
      |    def restart(): Unit
      |    def close(): Unit
      |
      |  private def after(before: View, post: Post, change: F.Transition): View =
      |    val work = change.requests.zipWithIndex.map((r, i) => Work(post.id, i + 1, r))
      |    View(before.revision + 1, change.next, before.work ++ work)
      |
      |  private def prepare(host: Probe, sample: Sample, key: String): (View, Post) =
      |    val before = sample.prefix.foldLeft(View(0L, F.State(), Nil)): (prior, index) =>
      |      val start = samples(index)
      |      val post = Post(key, "step" + index, prior.revision, start.event)
      |      if host.submit(post) != Result.Accepted then sys.error(s"Setup failed for $post")
      |      after(prior, post, start.expected.getOrElse(sys.error("Invalid sample path")))
      |    if host.read(key) != before then sys.error(s"Incorrect starting view for $key")
      |    (before, Post(key, "current", before.revision, sample.event))
      |
      |  private def compete(host: Probe, sample: Sample, shared: Boolean, change: F.Transition): Unit =
      |    val (before, a) = prepare(host, sample, "A")
      |    val b = if shared then prepare(host, sample, "B")._2 else a.copy(id = "competing")
      |    val (left, right) = host.race(a, b)
      |    val (winner, loser) = (left, right) match
      |      case (Result.Accepted, Result.Refused) => (a, b)
      |      case (Result.Refused, Result.Accepted) => (b, a)
      |      case other => sys.error(s"Expected one winner for $a and $b, got $other")
      |    host.restart()
      |    val expected = after(before, winner, change)
      |    if host.read(winner.key) != expected || (shared && host.read(loser.key) != before) then
      |      sys.error(s"Partial commit or lost work after $winner")
      |    if host.submit(winner) != Result.Duplicate || host.submit(loser) != Result.Refused then
      |      sys.error(s"Retry changed the result for $winner")
      |    if host.submit(winner.copy(revision = expected.revision)) != Result.Refused then
      |      sys.error(s"Conflicting reuse of command identity for $winner")
      |    if host.read(winner.key) != expected || (shared && host.read(loser.key) != before) then
      |      sys.error(s"Retry changed state or work for $winner")
      |
      |  private def recover(host: Probe, sample: Sample, change: F.Transition): Unit =
      |    val (before, post) = prepare(host, sample, "A")
      |    host.loseReply(post)
      |    host.restart()
      |    val expected = after(before, post, change)
      |    val outcome = host.read(post.key)
      |    val retry = host.submit(post)
      |    val confirmed = outcome == expected && retry == Result.Duplicate
      |    val absent = outcome == before && retry == Result.Accepted
      |    if !(confirmed || absent) || host.read(post.key) != expected then
      |      sys.error(s"Ambiguous write not reconciled for $post")
      |
      |  private def contend(sample: Sample, change: F.Transition): Boolean =
      |    val earlier = sample.prefix.flatMap(i => samples(i).expected.toList.flatMap(_.resources))
      |    change.resources.exists(r => r.after.toLong * 2 > r.limit) &&
      |      change.resources.forall: r =>
      |        r.before.toLong + r.after <= r.limit &&
      |          earlier.filter(_.name == r.name).forall(e => e.after.toLong + r.before <= r.limit)
      |
      |  def checkHost(fresh: () => Probe): Int =
      |    verify()
      |    def run(test: Probe => Unit): Unit =
      |      val host = fresh()
      |      try test(host)
      |      finally host.close()
      |    val trials = samples.flatMap(s => s.expected.map(change => (s, change)))
      |    if trials.isEmpty then sys.error("No accepted sample. Add a reachable offer.")
      |    val shared = trials.filter(contend)
      |    trials.foreach((s, change) => run(compete(_, s, false, change)))
      |    trials.foreach((s, change) => run(recover(_, s, change)))
      |    shared.foreach((s, change) => run(compete(_, s, true, change)))
      |    shared.size""".stripMargin
