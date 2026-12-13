package vowfox.synth

final case class VerifierError(
    category: String,
    message: String,
    line: Option[Int] = None,
    column: Option[Int] = None,
    relatedClause: Option[String] = None,
    counterexample: Option[String] = None
) derives CanEqual:
  def diagnostic: String =
    val location = line.fold("")(l => s" at Dafny line $l")
    s"$category$location: ${relatedClause.getOrElse(message)}"
