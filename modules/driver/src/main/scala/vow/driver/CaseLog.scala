package vow.driver

import cats.syntax.all.*
import vow.Flow
import vow.syntax.Parser

private[driver] object CaseLog:
  enum Command derives CanEqual:
    case Post(id: String, at: Long, event: String)
    case Schedule(id: String, due: Long, event: String)
    case Fire(id: String)
    case Ack(work: String)
    case Defer(work: String, due: Long)
    case Tick
    case Pending(readyOnly: Boolean)

  final case class Pending(id: String, message: String, due: Long)
  final case class Timer(id: String, due: Long, event: String)
  type Result[A] = Either[Response, A]

  def invalid(why: String): Response =
    Response(1, "V410 " + why)

  private def parse(line: String): Result[Command] =
    def number(token: String): Result[Long] =
      token.toLongOption.filter(_ >= 0).toRight(invalid("Invalid saved number."))
    line.split(" ", 4).toList match
      case List("post", id, at, event)      => number(at).map(Command.Post(id, _, event))
      case List("schedule", id, due, event) => number(due).map(Command.Schedule(id, _, event))
      case List("fire", id)                 => Right(Command.Fire(id))
      case List("ack", work)                => Right(Command.Ack(work))
      case List("defer", work, due)         => number(due).map(Command.Defer(work, _))
      case _                                => Left(invalid("Unknown case log entry."))

  def upgrade(original: CaseLog, target: FlowFile): Result[CaseLog] =
    val prior   = original.file.flow
    val current = target.flow
    if prior.name.text != current.name.text || prior.contracts != current.contracts then
      Left(invalid("Flow name, external contract or protected participant changed."))
    else
      def empty(file: FlowFile): CaseLog =
        new CaseLog(file, file.flow.keys, original.budget)
      val start: Result[(CaseLog, CaseLog)] = Right(empty(original.file) -> empty(target))
      original.entries.zipWithIndex.foldLeft(start): (pair, entry) =>
        val (line, index) = entry
        for
          books   <- pair
          command <- parse(line)
          a       <- books._1.perform(command, Long.MaxValue)
          b <- books._2.perform(command, Long.MaxValue).leftMap(error =>
                 error.copy(text = s"Entry ${index + 1} failed. ${error.text}")
               )
          (before, oldResult) = a
          (after, newResult)  = b
          _ <- Either.cond(
                 oldResult == newResult && before.revision == after.revision &&
                   prior.finished(before.state) == current.finished(after.state) &&
                   prior.evidence(before.state, before.labels) == current.evidence(
                     after.state,
                     after.labels
                   ) &&
                   after.entries.lastOption.contains(line),
                 (),
                 invalid(
                   s"Entry ${index + 1} changes the result, pending work or protected evidence."
                 )
               )
        yield before -> after
      .map(_._2)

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
          lines.tail.foldLeft[Result[CaseLog]](Right(fresh)): (acc, line) =>
            for
              log     <- acc
              command <- parse(line)
              updated <- log.perform(command, Long.MaxValue)
            yield updated._1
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
  import CaseLog.Command
  import CaseLog.Result
  import CaseLog.invalid

  private val flow = file.flow

  private def header: String =
    s"vow-case 1 ${file.digest} "

  def serialize: String =
    ((header + chain) +: entries).mkString("", "\n", "\n")

  private def saved(line: String, result: String): Result[(CaseLog, String)] =
    if entries.size >= budget then Left(Response(3, "V403 Case log exceeds --budget."))
    else
      val checksum =
        Parser.digest(chain + "\n" + line + "\n" + result + "\n" + flow.describe(state, labels))
      Right(copy(entries = entries :+ line, chain = checksum) -> result)

  private def event(text: String): Result[(Flow.Message, Vector[String])] =
    val input = Driver.Input("event", text)
    Parser.delivery(text).flatMap(flow.read(_, labels)).leftMap(input.failure)

  private def deliver(
      id: String,
      message: Flow.Message,
      names: Vector[String],
      line: String,
      timed: Boolean
  ): Result[(CaseLog, String)] =
    flow.step(state, message, budget) match
      case Left(e) if timed && e.code == "REJECT" =>
        saved(line, "TIMER REJECTED " + id + " " + e.detail)
      case Left(e) => Left(Response(if e.code == "V403" then 3 else 1, s"${e.code} ${e.detail}"))
      case Right(step) =>
        val outgoing = step.outgoing.zipWithIndex.map: (request, n) =>
          CaseLog.Pending(s"$id.${n + 1}", flow.render(request, names), 0L)
        val result =
          (s"ACCEPTED $id" :: outgoing.map(r => s"QUEUED ${r.id} ${r.message}")).mkString("\n")
        copy(
          labels = names,
          state = step.state,
          revision = revision + 1,
          requests = requests ++ outgoing
        ).saved(line, result)

  private def submit(
      id: String,
      number: Long,
      text: String,
      timed: Boolean
  ): Result[(CaseLog, String)] =
    if !id.matches("[A-Za-z0-9]{1,80}") || number < 0 then
      Left(invalid("Use a 1-80 character alphanumeric ID and a nonnegative revision or time."))
    else
      event(text).flatMap: (message, names) =>
        val canonical = flow.render(message, names)
        val line      = s"${if timed then "schedule" else "post"} $id $number $canonical"
        commands.get(id) match
          case Some(previous) if previous == line => Right(this -> s"DUPLICATE $id")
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
            else log.deliver(id, message, names, line, false)

  def perform(command: Command, now: Long): Result[(CaseLog, String)] =
    command match
      case Command.Post(id, at, value)      => submit(id, at, value, false)
      case Command.Schedule(id, due, value) => submit(id, due, value, true)
      case Command.Fire(id) =>
        timers.find(t => t.id == id && t.due <= now).toRight(invalid("Timer is not due.")).flatMap:
          timer =>
            event(timer.event).flatMap: (message, names) =>
              copy(timers = timers.filterNot(_.id == id)).deliver(
                id,
                message,
                names,
                s"fire $id",
                true
              )
      case Command.Tick =>
        timers.filter(_.due <= now).minByOption(_.due) match
          case None        => Right(this -> "NO DUE TIMERS")
          case Some(timer) => perform(Command.Fire(timer.id), now)
      case Command.Ack(id) if completed(id) => Right(this -> s"ALREADY ACKNOWLEDGED $id")
      case Command.Ack(id) if requests.exists(_.id == id) =>
        copy(requests = requests.filterNot(_.id == id), completed = completed + id).saved(
          s"ack $id",
          s"ACKNOWLEDGED $id"
        )
      case Command.Defer(id, due) if due >= 0 && requests.exists(_.id == id) =>
        val updated = requests.map(r => if r.id == id then r.copy(due = due) else r)
        copy(requests = updated).saved(s"defer $id $due", s"DEFERRED $id until $due")
      case Command.Pending(readyOnly) =>
        val work = requests.filter(r => !readyOnly || r.due <= now).map(r =>
          s"REQUEST ${r.id} at ${r.due} ${r.message}"
        )
        val clock = timers.filter(t => !readyOnly || t.due <= now).map(t =>
          s"TIMER ${t.id} at ${t.due} ${t.event}"
        )
        Right(this -> (work ++ clock).mkString("\n"))
      case _ => Left(invalid("Unknown request or invalid retry time."))

  def show(result: String): Response =
    val status = if flow.finished(state) then "FINISHED" else "OPEN"
    val summary =
      s"$status | revision $revision | ${requests.size} requests | ${timers.size} timers"
    Response(
      0,
      List(result, summary, flow.describe(state, labels)).filter(_.nonEmpty).mkString("\n")
    )
