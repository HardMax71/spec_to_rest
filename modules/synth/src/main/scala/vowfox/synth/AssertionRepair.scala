package vowfox.synth

final case class AssertionSite(
    operation: String,
    clauseLine: Int,
    insertionLine: Int,
    verified: Boolean
) derives CanEqual

private[synth] object AssertionRepair:
  final case class Proposal(site: AssertionSite, body: String, source: String, block: String)

  private val transfer =
    """\b(return|yield|break|continue|goto|assume|expect|modify|if|match|forall|calc|by)\b|//|/\*|\*/|["#]""".r
  private val simple = """[a-zA-Z0-9_ .()+*/%!<>=\[\],&|\-]+""".r

  // A failing verification batch lists obligations that held as well as
  // those that failed. Only narrow a batch with a matching Dafny diagnostic.
  private val location =
    """.*\.dfy\((\d+),\d+\): (?:Error|Related location): (.+)""".r

  private def pinpoint(
      name: String,
      errors: List[VerifierError],
      run: VerifierRun
  ): Option[VerifierError] =
    if errors.isEmpty || run.errorsFor(name) != errors then None
    else
      errors match
        case one :: Nil => Some(one)
        case _ =>
          val diagnostic = (run.rawStdout + "\n" + run.rawStderr).linesIterator.collect:
            case location(n, text) => (n.toIntOption, text)
          .toList
          val matching = errors.filter: error =>
            diagnostic.exists: (number, message) =>
              number == error.line && (error.category match
                case "postcondition_violation" =>
                  message.startsWith("this is the postcondition that could not be proved")
                case "loop_invariant_not_established" =>
                  message.startsWith("this loop invariant could not be proved on entry")
                case "loop_invariant_failure" => message.startsWith(
                    "this invariant could not be proved to be maintained by the loop"
                  )
                case _ => false
              )
          val sites = matching.map(e => (e.line, e.category)).distinct
          matching.headOption.filter(_ => sites.size == 1)

  def propose(
      name: String,
      block: String,
      record: IterationRecord,
      run: VerifierRun
  ): Option[Proposal] =
    val lines        = record.fullCandidate.linesIterator.toVector
    val bodyLines    = record.body.linesIterator.toVector
    val methodStarts = lines.indices.filter(i => lines(i).trim.startsWith(s"method $name("))
    val bodyIndex    = block.indexOf(record.body)
    for
      error <- pinpoint(name, record.errors, run)
      line  <- error.line.filter(_ > 0)
      text  <- lines.lift(line - 1).map(_.trim.stripSuffix(";"))
      if error.relatedClause.contains(text)
      start <- methodStarts.headOption.filter(_ => methodStarts.size == 1)
      open  <- lines.indices.find(i => i > start && lines(i).trim == "{")
      if line > start + 1 && bodyLines.nonEmpty && record.body.trim.nonEmpty
      if bodyIndex >= 0 && bodyIndex == block.lastIndexOf(record.body)
      if transfer.findFirstIn(record.body).isEmpty
      if lines.slice(open + 1, open + 1 + bodyLines.size).map(_.trim) == bodyLines.map(_.trim)
      if lines.lift(open + 1 + bodyLines.size).exists(_.trim == "}")
      location      <- place(error.category, text, bodyLines, line - open - 2)
      (index, claim) = location
      if simple.matches(claim) && !claim.contains("/*") && !claim.contains("//")
      if !claim.contains("*/") && !claim.contains(":=")
      statement = s"assert $claim;"
      if !bodyLines.exists(_.trim == statement)
      pad     = bodyLines.lift((index - 1).max(0)).getOrElse("").takeWhile(_.isWhitespace)
      updated = bodyLines.patch(index, Vector(pad + statement), 0).mkString("\n")
      changed = block.patch(bodyIndex, updated, record.body.length)
      if ResponseParser.extractMethodBody(changed, name).contains(updated)
      source =
        lines.patch(open + 1 + index, Vector("  " + pad + statement), 0).mkString("\n") + "\n"
    yield Proposal(
      AssertionSite(name, line, open + 2 + index, verified = false),
      updated,
      source,
      changed
    )

  private def place(
      category: String,
      clause: String,
      body: Vector[String],
      offset: Int
  ): Option[(Int, String)] =
    val loops  = body.indices.filter(i => body(i).trim.startsWith("while "))
    val braces = body.filter(l => l.contains('{') || l.contains('}')).map(_.trim)
    category match
      case "postcondition_violation"
          if offset < -1 && clause.startsWith("ensures ") &&
            loops.isEmpty && braces.isEmpty && body.lastOption.exists(_.trim.endsWith(";")) =>
        Some(body.size -> clause.stripPrefix("ensures ").trim)
      case "loop_invariant_failure" | "loop_invariant_not_established"
          if clause.startsWith("invariant ") && braces == Vector("{", "}") =>
        for
          loop <- loops.headOption.filter(_ => loops.size == 1)
          open  = body.indexWhere(_.trim == "{")
          close = body.indexWhere(_.trim == "}")
          if loop < offset && offset < open && close > open && body.lift(offset).exists(
            _.trim.stripSuffix(";") == clause
          )
          if body.slice(loop + 1, open).forall(l =>
            l.trim.startsWith("invariant ") || l.trim.startsWith("decreases ")
          )
          if body.lift(close - 1).exists(_.trim.endsWith(";"))
        yield
          (if category == "loop_invariant_failure" then close else loop) -> clause.stripPrefix(
            "invariant "
          ).trim
      case _ => None
