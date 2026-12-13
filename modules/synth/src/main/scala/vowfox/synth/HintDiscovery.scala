package vowfox.synth

import cats.effect.IO
import io.circe.Json

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat

/** Discovery proposes a review queue. Only the curated HintLibrary can feed the prompt. */
object HintDiscovery:
  enum Pattern(val suggestion: String) derives CanEqual:
    case Reveal extends Pattern("Reveal the relevant opaque definition before using its body.")
    case Membership extends Pattern(
          "Establish whether the key is present before looking it up or inserting it."
        )
    case Equality
        extends Pattern("State an intermediate equality between the update and the expected value.")
    case Freeze    extends Pattern("Save a pre-update expression in a ghost variable.")
    case Invariant extends Pattern("State the relation preserved at the loop boundary.")

  final case class Evidence private[synth] (category: String, pattern: Pattern, fingerprint: String)
  final case class Candidate(category: String, pattern: Pattern, provenance: List[String]):
    def json: Json =
      Json.obj(
        "category"   -> Json.fromString(category),
        "pattern"    -> Json.fromString(pattern.toString),
        "suggestion" -> Json.fromString(pattern.suggestion),
        "status"     -> Json.fromString("needs_review"),
        "provenance" -> Json.fromValues(provenance.map(Json.fromString))
      )

  def group(records: List[Evidence]): List[Candidate] =
    records.groupBy(r => r.category -> r.pattern).toList.map:
      case ((category, pattern), occurrences) =>
        Candidate(category, pattern, occurrences.map(_.fingerprint).distinct.sorted)
    .sortBy(c => c.category -> c.pattern.toString)

  private val unsupported =
    """(?i)\b(assume|expect|axiom|include|extern|abstract|modify|admit|provide|yield|print)\b|\{\s*:|decreases\s*\*|:\||/\*|\*/""".r
  private val reveal     = """reveal\s+[A-Za-z_][A-Za-z_0-9.]*\s*\(\s*\)\s*;""".r
  private val freeze     = """ghost\s+var\s+\w+\s*:=\s*[^;{}]+;""".r
  private val membership = """\b(in)\b""".r
  private val assertion  = """assert\s+([^;{}]+);""".r
  private val invariant  = """invariant\s+[^;{}]+""".r

  private def pattern(line: String): Option[Pattern] =
    line.trim match
      case reveal()                                                   => Some(Pattern.Reveal)
      case freeze()                                                   => Some(Pattern.Freeze)
      case assertion(claim) if membership.findFirstIn(claim).nonEmpty => Some(Pattern.Membership)
      case assertion(claim) if claim.contains("==") && !claim.contains("==>") =>
        Some(Pattern.Equality)
      case invariant() => Some(Pattern.Invariant)
      case _           => None

  // Keep the entire program, including any helper and caller contracts, identical
  // except for a single inserted proof line. Never interpolate that line into a hint.
  private def insertion(before: String, after: String): Option[Pattern] =
    val previous = before.linesIterator.toVector
    val current  = after.linesIterator.toVector
    val first    = previous.zip(current).takeWhile((a, b) => a == b).size
    val code     = current.map(_.split("//", 2).headOption.getOrElse(""))
    if current.size != previous.size + 1 || current.patch(first, Nil, 1) != previous ||
      code.exists(line =>
        unsupported.findFirstIn(line).nonEmpty || line.contains('"')
      )
    then None
    else code.lift(first).flatMap(pattern)

  private def identify(before: String, after: String): String =
    val bytes = (before + "\u0000" + after).getBytes(StandardCharsets.UTF_8)
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

  def replay(
      before: String,
      after: String,
      verifier: DafnyVerifier,
      timeoutSec: Int
  ): IO[Either[String, Option[Evidence]]] =
    insertion(before, after) match
      case None => IO.pure(Right(None))
      case Some(change) =>
        verifier.verify(before, timeoutSec).flatMap:
          case Left(_) => IO.pure(Left("failed to replay the previous attempt"))
          case Right(previous) =>
            val failure = previous.methods.filterNot(_.succeeded) match
              case method :: Nil
                  if previous.exitCode == 4 && method.name.endsWith(" (correctness)") =>
                method.errors.map(_.category).distinct match
                  case category :: Nil
                      if HintLibrary.categories(category) && category != "timeout" =>
                    Some(method.name.stripSuffix(" (correctness)") -> category)
                  case _ => None
              case _ => None
            failure match
              case None => IO.pure(Right(None))
              case Some((name, category)) =>
                verifier.verify(after, timeoutSec).map:
                  case Left(_) => Left("failed to replay the proposed repair")
                  case Right(result) =>
                    Right(Option.when(
                      result.exitCode == 0 && result.verifiedFor(name) && result.methods.forall(
                        _.succeeded
                      )
                    )(
                      Evidence(category, change, identify(before, after))
                    ))
