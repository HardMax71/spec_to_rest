package vow.driver

import cats.syntax.all.*
import vow.Flow
import vow.syntax.Parser

private[driver] object CaseLog:
  enum Command derives CanEqual:
    case Post(id: String, at: Long, event: String)
    case Schedule(id: String, due: Long, event: String)
    case Fire(id: String)
    case Claim(work: String, duration: Long)
    case Ack(work: String, token: Option[Long])
    case Defer(work: String, due: Long, token: Option[Long])
    case Tick
    case Pending(readyOnly: Boolean)

  final case class Lease(token: Long, start: Long, until: Long)

  final case class Pending(id: String, message: String, due: Long, lease: Option[Lease] = None):
    def ready(now: Long): Boolean =
      due <= now && lease.forall(_.until <= now)

    def authorized(token: Option[Long], now: Long): Boolean =
      lease.fold(token.isEmpty)(l => token.contains(l.token) && l.start <= now && now < l.until)

  final case class Timer(id: String, due: Long, event: String)
  type Result[A] = Either[Response, A]

  def invalid(why: String): Response =
    Response(1, "V410 " + why)

  final case class Applied(log: CaseLog, result: String):
    def agreesWith(candidate: Applied): Boolean =
      result == candidate.result && log.revision == candidate.log.revision &&
        log.flow.finished(log.state) == candidate.log.flow.finished(candidate.log.state) &&
        log.flow.evidence(log.state, log.labels) ==
        candidate.log.flow.evidence(candidate.log.state, candidate.log.labels)

  final private case class Entry(command: Command, now: Long):
    def replay(log: CaseLog): Result[Applied] =
      log.perform(command, now)

  final private case class Replay(original: CaseLog, candidate: CaseLog)

  private def parse(line: String): Result[Entry] =
    def number(token: String): Result[Long] =
      token.toLongOption.filter(_ >= 0).toRight(invalid("Invalid saved number."))
    def stamped(text: String): Result[Command] =
      text.split(" ").toList match
        case List("claim", work, duration) => number(duration).map(Command.Claim(work, _))
        case List("ack", work, token)      => number(token).map(n => Command.Ack(work, Some(n)))
        case List("defer", work, due, token) =>
          (number(due), number(token)).mapN((d, n) => Command.Defer(work, d, Some(n)))
        case _ => Left(invalid("Invalid saved lease operation."))
    line.split(" ", 3).toList match
      case List("at", time, cmd) => (stamped(cmd), number(time)).mapN(Entry.apply)
      case _ =>
        val command: Result[Command] = line.split(" ", 4).toList match
          case List("post", id, at, event)      => number(at).map(Command.Post(id, _, event))
          case List("schedule", id, due, event) => number(due).map(Command.Schedule(id, _, event))
          case List("fire", id)                 => Right(Command.Fire(id))
          case List("ack", work)                => Right(Command.Ack(work, None))
          case List("defer", work, due)         => number(due).map(Command.Defer(work, _, None))
          case _                                => Left(invalid("Unknown case log entry."))
        command.map(Entry(_, Long.MaxValue))

  def upgrade(original: CaseLog, target: FlowFile): Result[CaseLog] =
    val prior   = original.file.flow
    val current = target.flow
    if prior.name.text != current.name.text || prior.contracts != current.contracts then
      Left(invalid("Flow name, external contract or protected participant changed."))
    else
      def empty(file: FlowFile): CaseLog =
        new CaseLog(file, file.flow.keys, original.budget)
      val start = Replay(empty(original.file), empty(target))
      original.entries.zipWithIndex.foldLeftM(start): (logs, item) =>
        val (line, index) = item
        for
          entry  <- parse(line)
          before <- entry.replay(logs.original)
          after <- entry.replay(logs.candidate).leftMap(error =>
                     error.copy(text = s"Entry ${index + 1} failed. ${error.text}")
                   )
          _ <- Either.cond(
                 before.agreesWith(after) && after.log.entries.lastOption.contains(line),
                 (),
                 invalid(
                   s"Entry ${index + 1} changes the result, pending work or protected evidence."
                 )
               )
        yield Replay(before.log, after.log)
      .map(_.candidate)

  def restore(file: FlowFile, saved: Option[String], budget: Int): Result[CaseLog] =
    val fresh = new CaseLog(file, labels = file.flow.keys, budget = budget)
    saved match
      case None => Right(fresh)
      case Some(value) =>
        val lines = value.linesIterator.toList
        if !lines.headOption.exists(_.startsWith(fresh.header)) then
          Left(invalid(
            "Case format or process hash changed. Keep the original file and use its pinned flow."
          ))
        else if lines.tail.size > budget then
          Left(Response(3, "V403 Case log exceeds --budget."))
        else
          lines.tail.foldLeftM(fresh): (log, line) =>
            parse(line).flatMap(_.replay(log)).map(_.log)
          .flatMap(log =>
            Either.cond(
              log.serialize == value,
              log,
              invalid("Case checksum or replay mismatch. No changes written.")
            )
          )

final private[driver] case class CaseLog private (
    file: FlowFile,
    labels: Vector[String],
    budget: Int,
    state: Flow.State = Map.empty,
    revision: Long = 0L,
    commands: Map[String, String] = Map.empty,
    requests: Vector[CaseLog.Pending] = Vector.empty,
    timers: Vector[CaseLog.Timer] = Vector.empty,
    completed: Set[String] = Set.empty,
    entries: Vector[String] = Vector.empty,
    chain: String = ""
):
  import CaseLog.Applied
  import CaseLog.Command
  import CaseLog.Result
  import CaseLog.invalid

  private val flow = file.flow

  private def header: String =
    s"vow-case 1 ${file.digest} "

  def serialize: String =
    ((header + chain) +: entries).mkString("", "\n", "\n")

  private def saved(line: String, result: String): Result[Applied] =
    if entries.size >= budget then Left(Response(3, "V403 Case log exceeds --budget."))
    else
      val checksum =
        Parser.digest(chain + "\n" + line + "\n" + result + "\n" + flow.describe(state, labels))
      Right(Applied(copy(entries = entries :+ line, chain = checksum), result))

  private def event(text: String): Result[Flow.Input] =
    val input = Driver.Input("event", text)
    Parser.delivery(text).flatMap(flow.read(_, labels)).leftMap(input.failure)

  private def deliver(
      id: String,
      input: Flow.Input,
      line: String,
      timed: Boolean
  ): Result[Applied] =
    flow.step(state, input.message, budget) match
      case Left(e) if timed && e.code == "REJECT" =>
        saved(line, "TIMER REJECTED " + id + " " + e.detail)
      case Left(e) => Left(Response(if e.code == "V403" then 3 else 1, s"${e.code} ${e.detail}"))
      case Right(step) =>
        val outgoing = step.outgoing.zipWithIndex.map: (request, n) =>
          CaseLog.Pending(s"$id.${n + 1}", flow.render(request, input.labels), 0L)
        val result =
          (s"ACCEPTED $id" :: outgoing.map(r => s"QUEUED ${r.id} ${r.message}")).mkString("\n")
        copy(
          labels = input.labels,
          state = step.state,
          revision = revision + 1,
          requests = requests ++ outgoing
        ).saved(line, result)

  private def submit(
      id: String,
      number: Long,
      text: String,
      timed: Boolean
  ): Result[Applied] =
    if !id.matches("[A-Za-z0-9]{1,80}") || number < 0 then
      Left(invalid("Use a 1-80 character alphanumeric ID and a nonnegative revision or time."))
    else
      event(text).flatMap: input =>
        val canonical = flow.render(input.message, input.labels)
        val line      = s"${if timed then "schedule" else "post"} $id $number $canonical"
        commands.get(id) match
          case Some(previous) if previous == line => Right(Applied(this, s"DUPLICATE $id"))
          case Some(_)                            => Left(invalid("ConflictingId " + id))
          case None if !timed && number != revision =>
            Left(invalid(s"StaleRevision | expected $number | current $revision"))
          case None =>
            val log = copy(commands = commands.updated(id, line))
            if timed then
              log.copy(timers = timers :+ CaseLog.Timer(id, number, canonical)).saved(
                line,
                s"SCHEDULED $id at $number"
              )
            else log.deliver(id, input, line, timed = false)

  private def authorize(id: String, token: Option[Long], now: Long, entry: String): Result[String] =
    requests.find(_.id == id).toRight(invalid("Unknown request.")).flatMap: request =>
      Either.cond(
        request.authorized(token, now),
        token.fold(entry)(n => s"at $now $entry $n"),
        invalid("Missing, stale or expired claim token.")
      )

  def perform(command: Command, now: Long): Result[Applied] =
    command match
      case Command.Post(id, at, value)      => submit(id, at, value, timed = false)
      case Command.Schedule(id, due, value) => submit(id, due, value, timed = true)
      case Command.Fire(id) =>
        timers.find(t => t.id == id && t.due <= now).toRight(invalid("Timer is not due.")).flatMap:
          timer =>
            event(timer.event).flatMap: input =>
              copy(timers = timers.filterNot(_.id == id)).deliver(
                id,
                input,
                s"fire $id",
                timed = true
              )
      case Command.Tick =>
        timers.filter(_.due <= now).minByOption(_.due) match
          case None        => Right(Applied(this, "NO DUE TIMERS"))
          case Some(timer) => perform(Command.Fire(timer.id), now)
      case Command.Claim(id, duration) =>
        requests.find(_.id == id).toRight(invalid("Unknown request.")).flatMap: request =>
          if !request.ready(now) then Left(invalid("Request is deferred or already claimed."))
          else if duration <= 0L || now < 0L || duration > Long.MaxValue - now then
            Left(invalid("Use a positive claim duration in milliseconds within the clock range."))
          else
            val lease   = CaseLog.Lease(entries.size.toLong + 1L, now, now + duration)
            val updated = requests.map(r => if r.id == id then r.copy(lease = Some(lease)) else r)
            copy(requests = updated).saved(
              s"at $now claim $id $duration",
              s"CLAIMED $id token ${lease.token} until ${lease.until} ${request.message}"
            )
      case Command.Ack(id, _) if completed(id) => Right(Applied(this, s"ALREADY ACKNOWLEDGED $id"))
      case Command.Ack(id, token) =>
        authorize(id, token, now, s"ack $id").flatMap: entry =>
          copy(requests = requests.filterNot(_.id == id), completed = completed + id).saved(
            entry,
            s"ACKNOWLEDGED $id"
          )
      case Command.Defer(id, due, token) if due >= 0 =>
        authorize(id, token, now, s"defer $id $due").flatMap: entry =>
          val updated = requests.map: r =>
            if r.id == id then r.copy(due = due, lease = r.lease.map(_.copy(until = now))) else r
          copy(requests = updated).saved(entry, s"DEFERRED $id until $due")
      case Command.Pending(readyOnly) =>
        val work = requests.filter(r => !readyOnly || r.ready(now)).map: r =>
          val time = r.lease.fold(r.due)(l => l.until.max(r.due))
          s"REQUEST ${r.id} at $time ${r.message}"
        val clock = timers.filter(t => !readyOnly || t.due <= now).map(t =>
          s"TIMER ${t.id} at ${t.due} ${t.event}"
        )
        Right(Applied(this, (work ++ clock).mkString("\n")))
      case _ => Left(invalid("Unknown request or invalid retry time."))

  def show(result: String): Response =
    val status = if flow.finished(state) then "FINISHED" else "OPEN"
    val summary =
      s"$status | revision $revision | ${requests.size} requests | ${timers.size} timers"
    Response(
      0,
      List(result, summary, flow.describe(state, labels)).filter(_.nonEmpty).mkString("\n")
    )
