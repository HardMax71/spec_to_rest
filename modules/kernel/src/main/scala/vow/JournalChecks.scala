package vow

final private[vow] case class JournalChecks(calls: String, methods: String)

private[vow] object JournalChecks:
  def count(checked: Verify.Checked): Long =
    checked.replays.journals.map(_.readings.size.toLong).sum

  def emit(
      suite: ScalaChecks.Suite,
      original: Verify.Checked,
      next: Plan,
      migration: Option[Migration]
  ): JournalChecks =
    val lines = original.plan.journal.iterator.flatMap: policy =>
      original.replays.journals.iterator.flatMap: run =>
        val data = new suite.Data(next, suite.decision, "D", run.keys)
        val old  = new suite.Data(original.plan, "Previous", "P", run.keys)
        val checks = run.readings.iterator.zipWithIndex.map: (step, index) =>
          val input      = step.input
          val previous   = migration.fold("")(_ => old.post(input, policy) + ", ")
          val translated = migration.fold(input)(Ledger.translatePost(input, _))
          val command    = data.post(translated, policy)
          val decision   = suite.expected(migration.fold(step.outcome)(_.outcome(step.outcome)), data)
          s"""    replay.check($previous$command, $decision, ${step.revision}L, "${run
              .label} step ${index + 1}")"""
        checks ++ Iterator.single(s"""    replay.finish("${run.label}")""")
    val batches = lines.grouped(24).zipWithIndex.map: (batch, index) =>
      s"  private def history$index(replay: Replay): Unit =\n" + batch.mkString("\n")
    .toVector
    if batches.isEmpty then JournalChecks("", "")
    else
      val calls = batches.indices.map(i => s"    history$i(replay)").mkString(
        "\n    val replay = new Replay\n",
        "\n",
        ""
      )
      val priorBook = migration.fold("")(_ => "\n    private var prior = P.Journal.empty")
      val previous  = migration.fold("")(_ => "previous: P.Journal.Input, ")
      val convert = migration.fold("")(_ =>
        """
          |      if !U.post(previous).contains(input) then sys.error(label + " | incorrect converted post")
          |      prior = prior.append(previous).getOrElse(prior)""".stripMargin
      )
      val compare = migration.fold("")(_ =>
        """
          |      if !U.journal(prior).exists(same) then sys.error(label + " | incorrect journal migration")
          |      prior = P.Journal.empty""".stripMargin
      )
      val helper =
        s"""
           |
           |  private final class Replay:
           |    private var book = D.Journal.empty$priorBook
           |
           |    def check(${previous}input: D.Journal.Input, expected: D.Decision, revision: Long, label: String): Unit =$convert
           |      val result = book.append(input)
           |      val actual = result match
           |        case Left(reason) => D.Decision.Reject(reason)
           |        case Right(updated) =>
           |          book = updated
           |          val last = book.entries.last
           |          D.Decision.Commit(last.state, last.requests)
           |      if actual != expected || book.revision != revision then
           |        sys.error(s"$$label | expected $$expected at $$revision, got $$actual at $${book.revision}")
           |
           |    def finish(label: String): Unit =
           |      def same(other: D.Journal.Book): Boolean =
           |        book.entries == other.entries && book.credits == other.credits
           |      if !D.Journal.restore(book.entries.map(_.post)).exists(same) then
           |        sys.error(label + " | journal replay changed evidence")$compare
           |      book = D.Journal.empty
           |
           |""".stripMargin
      JournalChecks(calls, helper + batches.mkString("\n\n"))
