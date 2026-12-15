package vow

object JournalRules:
  enum Command[+E, +I, +Q, +A] derives CanEqual:
    case Receive(event: E)
    case Amend(by: A, total: Q)
    case Correct(by: A, receipt: I, amount: Q)
    case Reverse(by: A, receipt: I)

  final case class Post[E, I, Q, A](
      id: I,
      expected: Long,
      command: Command[E, I, Q, A]
  ) derives CanEqual

  final case class Entry[S, E, R, I, Q, A](
      post: Post[E, I, Q, A],
      state: S,
      requests: List[R]
  ) derives CanEqual

abstract class JournalRules[S, E, R, I, Q <: scala.Int, A](
    amender: A,
    corrector: A,
    reverser: A
):
  import JournalRules.Command
  import JournalRules.Entry
  import JournalRules.Post

  type Input    = Post[E, I, Q, A]
  type Accepted = Entry[S, E, R, I, Q, A]

  protected def receive(previous: Option[S], event: E): Either[String, (S, List[R])]
  protected def balance(state: S): Option[(scala.Int, scala.Int)]
  protected def revise(state: S, total: scala.Int, left: scala.Int): Option[S]

  def event(id: I, expected: scala.Long, input: E): Input =
    Post(id, expected, Command.Receive(input))

  def amend(id: I, expected: scala.Long, by: A, total: Q): Input =
    Post(id, expected, Command.Amend(by, total))

  def correct(id: I, expected: scala.Long, by: A, receipt: I, amount: Q): Input =
    Post(id, expected, Command.Correct(by, receipt, amount))

  def reverse(id: I, expected: scala.Long, by: A, receipt: I): Input =
    Post(id, expected, Command.Reverse(by, receipt))

  final class Book private[JournalRules] (
      val entries: Vector[Accepted],
      private val posted: Map[I, Input],
      val credits: Map[I, scala.Int]
  ):
    def revision: scala.Long =
      entries.size.toLong

    def state: Option[S] =
      entries.lastOption.map(_.state)

    def append(input: Input): Either[String, Book] =
      posted.get(input.id) match
        case Some(prior) =>
          Left(if prior.equals(input) then "Duplicate" else "ConflictingId")
        case None if input.expected != revision => Left("StaleRevision")
        case None =>
          def commit(next: S, effects: List[R], updated: Map[I, scala.Int]): Book =
            val entry = Entry(input, next, effects)
            new Book(entries :+ entry, posted.updated(input.id, input), updated)

          def adjust(by: A, authority: A)(
              update: (
                  scala.Int,
                  scala.Int
              ) => Either[String, (scala.Int, scala.Long, Map[I, scala.Int])]
          ): Either[String, Book] =
            for
              _                     <- Either.cond(authority.equals(by), (), "Unauthorized")
              saved                 <- state.toRight("NotPending")
              current               <- balance(saved).toRight("NotPending")
              result                <- update(current._1, current._2)
              (total, left, updated) = result

              _    <- Either.cond(left > 0L && left <= total.toLong, (), "InvalidBalance")
              next <- revise(saved, total, left.toInt).toRight("InvalidBalance")
            yield commit(next, Nil, updated)

          def change(receipt: I, amount: scala.Int, total: scala.Int, left: scala.Int) =
            credits.get(receipt).toRight("UnknownReceipt").flatMap: prior =>
              if prior == 0 then Left("ReversedReceipt")
              else if prior == amount then Left("Unchanged")
              else
                val remaining = left.toLong + prior - amount
                Right((total, remaining, credits.updated(receipt, amount)))

          input.command match
            case Command.Receive(event) =>
              receive(state, event).map: (next, requests) =>
                val credit =
                  for
                    old     <- state.flatMap(balance)
                    current <- balance(next)
                    if old._2 > current._2
                  yield old._2 - current._2
                commit(next, requests, credit.fold(credits)(n => credits.updated(input.id, n)))
            case Command.Amend(by, replacement) =>
              adjust(by, amender): (total, left) =>
                if replacement == total then Left("Unchanged")
                else Right((replacement, left.toLong + replacement - total, credits))
            case Command.Correct(by, receipt, amount) =>
              adjust(by, corrector): (total, left) =>
                if amount <= 0 then Left("InvalidBalance")
                else change(receipt, amount, total, left)
            case Command.Reverse(by, receipt) =>
              adjust(by, reverser)((total, left) => change(receipt, 0, total, left))

  def empty: Book =
    new Book(Vector.empty, Map.empty, Map.empty)

  def restore(inputs: Iterable[Input]): Either[String, Book] =
    inputs.foldLeft[Either[String, Book]](Right(empty))((result, input) =>
      result.flatMap(_.append(input))
    )
