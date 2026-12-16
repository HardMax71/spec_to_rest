package vow

object JournalRules:
  final case class Delivery[S, R](state: S, requests: List[R])
  final case class Balance(total: scala.Int, remaining: scala.Int)
  final private case class Adjustment[I](
      total: scala.Int,
      remaining: scala.Long,
      credits: Map[I, scala.Int]
  ):
    def balance: Either[String, Balance] =
      Either.cond(
        remaining > 0L && remaining <= total.toLong,
        Balance(total, remaining.toInt),
        "InvalidBalance"
      )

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
  import JournalRules.Delivery
  import JournalRules.Entry
  import JournalRules.Post

  type Input    = Post[E, I, Q, A]
  type Accepted = Entry[S, E, R, I, Q, A]

  protected def receive(previous: Option[S], event: E): Either[String, Delivery[S, R]]
  protected def balance(state: S): Option[JournalRules.Balance]
  protected def revise(state: S, updated: JournalRules.Balance): Option[S]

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
              update: JournalRules.Balance => Either[String, JournalRules.Adjustment[I]]
          ): Either[String, Book] =
            for
              _       <- Either.cond(authority.equals(by), (), "Unauthorized")
              saved   <- state.toRight("NotPending")
              current <- balance(saved).toRight("NotPending")
              change  <- update(current)
              updated <- change.balance
              next    <- revise(saved, updated).toRight("InvalidBalance")
            yield commit(next, Nil, change.credits)

          def changeReceipt(receipt: I, amount: scala.Int, current: JournalRules.Balance) =
            credits.get(receipt).toRight("UnknownReceipt").flatMap: prior =>
              if prior == 0 then Left("ReversedReceipt")
              else if prior == amount then Left("Unchanged")
              else
                val remaining = current.remaining.toLong + prior - amount
                Right(JournalRules.Adjustment(
                  current.total,
                  remaining,
                  credits.updated(receipt, amount)
                ))

          input.command match
            case Command.Receive(event) =>
              receive(state, event).map: delivery =>
                val credit =
                  for
                    old     <- state.flatMap(balance)
                    current <- balance(delivery.state)
                    if old.remaining > current.remaining
                  yield old.remaining - current.remaining
                commit(
                  delivery.state,
                  delivery.requests,
                  credit.fold(credits)(n => credits.updated(input.id, n))
                )
            case Command.Amend(by, replacement) =>
              adjust(by, amender): current =>
                if replacement == current.total then Left("Unchanged")
                else
                  val remaining = current.remaining.toLong + replacement - current.total
                  Right(JournalRules.Adjustment(replacement, remaining, credits))
            case Command.Correct(by, receipt, amount) =>
              adjust(by, corrector): current =>
                if amount <= 0 then Left("InvalidBalance")
                else changeReceipt(receipt, amount, current)
            case Command.Reverse(by, receipt) =>
              adjust(by, reverser)(current => changeReceipt(receipt, 0, current))

  def empty: Book =
    new Book(Vector.empty, Map.empty, Map.empty)

  def restore(inputs: Iterable[Input]): Either[String, Book] =
    inputs.foldLeft[Either[String, Book]](Right(empty))((result, input) =>
      result.flatMap(_.append(input))
    )
