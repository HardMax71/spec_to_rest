package vow.driver

import vow.Problem

final case class Response(status: Int, text: String):
  def ascii: String =
    Response.ascii(text)

object Response:
  private def ascii(text: String): String =
    text.flatMap: c =>
      if c == '\n' || (c >= ' ' && c <= '~') then c.toString else f"\\u${c.toInt}%04x"

  private val incomplete = Set("V202", "V206", "V207", "V215", "V301", "V304")

  private[driver] def problems(input: Driver.Input, issues: List[Problem]): Response =
    val lines   = input.text.linesIterator.toVector
    val status  = if issues.forall(p => incomplete(p.code)) then 3 else 1
    val ordered = issues.sortBy(p => (p.at.line, p.at.column))
    def render(p: Problem): String =
      val index    = p.at.line
      val location = s"${input.path}:$index:${p.at.column}"
      val line     = lines.lift(index - 1).getOrElse("").replace('\t', ' ')
      val offset   = (p.at.column - 1).max(0).min(line.length)
      val start    = (offset - 69).max(0)
      val code     = line.slice(start, start + 140)
      val prefix   = ascii(line.slice(start, offset))
      val token =
        code.drop(offset - start).takeWhile(c => c.isLetterOrDigit || c == '_' || c == '.')
      val underline = " " * prefix.length + "^" * ascii(token).length.max(1)
      val verdict   = if incomplete(p.code) then "INCONCLUSIVE" else "ERROR"
      val snippet = Option.when(code.nonEmpty):
        val padding = " " * index.toString.length
        s"  $index | $code\n  $padding | $underline"
      val heading = s"$verdict ${p.code}  ${p.message}\n  --> $location"
      List(heading, snippet.getOrElse(""), p.hint).filter(_.nonEmpty).mkString("\n\n")
    val message = if issues.size > 1 && issues.forall(_.code == "V202") then
      val heading =
        s"INCONCLUSIVE V202  The budget ran out before ${issues.size} checks could finish."
      val checks = ordered.map: p =>
        s"  ${p.at.line}:${p.at.column}  ${p.message}"
      val advice = issues.map(_.hint).distinct.mkString("\n")
      s"$heading\n  --> ${input.path}:${ordered.head.at.line}:${ordered.head.at.column}\n\n${checks.mkString("\n")}\n\n$advice"
    else ordered.map(render).mkString("\n\n")
    Response(status, message)
