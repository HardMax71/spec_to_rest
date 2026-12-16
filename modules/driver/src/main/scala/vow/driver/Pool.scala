package vow.driver

import cats.syntax.all.*
import vow.Requirements
import vow.driver.CaseLog.Command
import vow.driver.CaseLog.Result
import vow.driver.CaseLog.invalid
import vow.syntax.Parser

private[driver] object Pool:
  final case class Update(response: Response, next: Option[String])

  private def valid(id: String): Boolean =
    id.matches("[A-Za-z0-9]{1,80}")

  private def parse(file: FlowFile, budget: Int, text: String): Result[Pool] =
    val parts = text.split("\n", 2)
    if parts.length != 2 || !parts.head.startsWith(s"vow-pool 1 ${file.digest} ") then
      Left(invalid("Expected a pool pinned to this flow. Check the file, flow and --case."))
    else
      val blocks = parts.last.split("\n\n", -1).toList
      if blocks.size > budget then Left(Response(3, "V403 Pool exceeds --budget."))
      else
        blocks.traverse: block =>
          block.split("\n", 2).toList match
            case List(id, content) if valid(id) =>
              CaseLog.restore(file, Some(content.stripSuffix("\n") + "\n"), budget).map(id -> _)
            case _ => Left(invalid("Invalid case in pool."))
        .flatMap: pairs =>
          val pool = Pool(file, pairs.toMap)
          Either.cond(pool.serialize == text, pool, invalid("Pool checksum or replay mismatch."))
            .flatMap(_.checked(budget))

  def perform(
      file: FlowFile,
      saved: Option[String],
      budget: Int,
      id: Option[String],
      command: Command,
      now: Long
  ): Result[Update] =
    id match
      case None if file.flow.capacities.nonEmpty =>
        Left(invalid("Shared capacity requires a pool and --case ID."))
      case None =>
        for
          prior   <- CaseLog.restore(file, saved, budget)
          applied <- prior.perform(command, now)
          after    = applied.log
        yield Update(
          after.show(applied.result),
          Option.when(prior.entries.size != after.entries.size)(after.serialize)
        )
      case Some(key) if !valid(key) => Left(invalid("Use a 1-80 character alphanumeric case ID."))
      case Some(key) =>
        for
          pool    <- saved.fold[Result[Pool]](Right(Pool(file, Map.empty)))(parse(file, budget, _))
          prior   <- pool.books.get(key).fold(CaseLog.restore(file, None, budget))(Right(_))
          applied <- prior.perform(command, now)
          after    = applied.log
          changed  = prior.entries.size != after.entries.size
          next <- if changed then pool.copy(books = pool.books.updated(key, after)).checked(budget)
                  else Right(pool)
        yield Update(
          after.show(s"CASE $key\n${applied.result}"),
          Option.when(changed)(next.serialize)
        )

  def upgrade(
      original: FlowFile,
      target: FlowFile,
      saved: String,
      budget: Int,
      path: String
  ): Result[(String, Response)] =
    Requirements.upgrade(original.flow, target.flow) match
      case Some(reason) => Left(Response(1, "V414 " + reason))
      case None if saved.startsWith("vow-pool ") =>
        for
          prior <- parse(original, budget, saved)
          pairs <- prior.books.toList.sortBy((id, _) => id).traverse: (key, book) =>
                     CaseLog.upgrade(book, target).leftMap(e =>
                       e.copy(text = s"Case $key | ${e.text}")
                     ).map(key -> _)
          next <- Pool(target, pairs.toMap).checked(budget)
        yield next.serialize -> Response(0, s"UPGRADED $path | ${pairs.size} cases")
      case None =>
        for
          book <- CaseLog.restore(original, Some(saved), budget)
          next <- CaseLog.upgrade(book, target)
        yield next.serialize -> next.show(s"UPGRADED $path")

final private[driver] case class Pool(file: FlowFile, books: Map[String, CaseLog]):
  private def serialize: String =
    val body =
      books.toList.sortBy((id, _) => id).map((id, log) => id + "\n" + log.serialize).mkString("\n")
    s"vow-pool 1 ${file.digest} ${Parser.digest(body)}\n$body"

  private def checked(budget: Int): CaseLog.Result[Pool] =
    if books.valuesIterator.map(_.entries.size.toLong).sum > budget.toLong then
      Left(Response(3, "V403 Pool exceeds --budget."))
    else
      file.flow.exceeded(books.values.map(_.state)) match
        case Some(capacity) => Left(Response(
            1,
            s"V411 ${capacity.name} capacity ${capacity.size} is occupied. Retry after a release."
          ))
        case None => Right(this)
