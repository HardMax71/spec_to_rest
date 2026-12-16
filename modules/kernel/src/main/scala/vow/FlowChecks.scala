package vow

import vow.Flow.Message
import vow.Flow.State
import vow.FlowNames.call
import vow.FlowNames.indent
import vow.FlowNames.list
import vow.ScalaTarget.Module

import scala.collection.mutable

final private[vow] class FlowChecks(api: FlowNames, name: String, digest: String):
  private val flow  = api.flow
  private val suite = new ScalaChecks.Suite(flow.actors.values.head.plan, name)
  private val inputs = flow.offers ++ flow.inlets.flatMap: port =>
    val id    = port.actor
    val shape = port.shape
    val plan  = flow.actors(id).plan
    val space = new Examples.Space(Route(None, shape), plan.schema, Examples.pivots(plan))
    space.cells.take(4).map(cell => Message(id, cell.input))

  private val width =
    inputs.flatMap(_.data.values.collect { case Scalar.Key(i) => i + 1 }).maxOption.getOrElse(0)
  private val keys =
    flow.keys ++ InputDomain.sampleKeys(flow.keys.toSet, (width - flow.keys.size).max(0))

  private val values = new FlowSamples(suite, api, "F", keys)

  private def example(
      before: State,
      message: Message,
      prefix: List[Int],
      outcome: Either[Flow.Failure, Flow.Step]
  ): String =
    val step    = outcome.toOption
    val failure = outcome.left.toOption.fold("None")(e => s"""Some("${e.code}")""")
    val result = step.fold("None"): out =>
      val resources = flow.capacities.map: c =>
        s"""F.Resource("${c.name}", ${c.size}, ${c.usage(before)}, ${c.usage(out.state)})"""
      val work = out.outgoing.map(m => values.record(m.actor, api.requests, m.data))
      val args = List(values.state(out.state), list(resources), list(work))
      "Some(" + call("F.Transition", args, 58) + ")"
    val duties = step.toList.flatMap(_.state.toList.sortBy((actor, _) => actor)).flatMap:
      (who, saved) =>
        flow.actors(who).plan.projections.flatMap(_.open(saved)).map: duty =>
          values.record(who, api.duties, duty)
    call(
      "Sample",
      List(
        "prefix = " + list(prefix.reverse.map(_.toString)),
        "state = " + values.state(before),
        "event = " + values.event(message),
        "expected = " + result,
        "duties = " + list(duties),
        "failure = " + failure,
        "done = " + step.exists(s => flow.finished(s.state)).toString
      )
    )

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
      s"  private def batch$index: Vector[Sample] =\n" + indent(call("Vector", batch), 4)
    .toVector
    val rows =
      ("Vector.empty[Sample]" +: batches.indices.map(i => s"batch$i")).mkString(" ++\n      ")
    val checks = name + "Checks"
    val program = s"""package vow.generated.flows
      |
      |object $checks:
      |  import _root_.vow.generated.flows.$name as F
      |
      |  final private case class Sample(
      |      prefix: List[Int],
      |      state: F.State,
      |      event: F.Event,
      |      expected: Option[F.Transition],
      |      duties: List[F.Commitment],
      |      failure: Option[String],
      |      done: Boolean
      |  )
      |
      |${suite.constants}
      |
      |${batches.mkString("\n\n")}
      |
      |  private lazy val samples =
      |    $rows
      |
      |  def main(args: Array[String]): Unit =
      |    verify()
      |    println("OK $name | ${data.size} transition samples | host not exercised")
      |
      |  def verify(): Unit =
      |    if F.model != "$digest" then
      |      sys.error("Rebuild the flow and its checks together")
      |    if samples.isEmpty then sys.error("No transition samples. Increase the analysis budget.")
      |    samples.zipWithIndex.foreach: (sample, index) =>
      |      val result = F.decide(sample.state, sample.event, $budget)
      |      def check[A](field: String, expected: A, actual: A)(using CanEqual[A, A]): Unit =
      |        if expected != actual then
      |          val trace = sample.prefix.map(i => samples(i).event) :+ sample.event
      |          val path = trace.mkString(" -> ")
      |          sys.error(s"Sample $${index + 1} ($$path) | $$field expected $$expected, got $$actual")
      |      val change = result.toOption
      |      check("failure", sample.failure, result.left.toOption.map(_.code))
      |      check("state", sample.expected.map(_.next), change.map(_.next))
      |      check("resources", sample.expected.map(_.resources), change.map(_.resources))
      |      check("requests", sample.expected.map(_.requests), change.map(_.requests))
      |      check("commitments", sample.duties, change.toList.flatMap(_.commitments))
      |      check("finished", sample.done, change.exists(t => F.finished(t.next)))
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
      |    val b = if shared then
      |      val (_, competing) = prepare(host, sample, "B")
      |      competing
      |    else a.copy(id = "competing")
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
