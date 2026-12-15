package vow.syntax

import cats.syntax.all.*
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.Token
import vow.Position
import vow.Problem
import vow.syntax.generated.VowLexer

import scala.jdk.CollectionConverters.*
import scala.language.unsafeNulls

object Format:
  def apply(text: String): Either[List[Problem], String] =
    val parsed = Parser.kind(text) match
      case Parser.Kind.Events    => Parser.events(text).void
      case Parser.Kind.Flow      => Parser.network(text).void
      case Parser.Kind.Library   => Parser.library(text).void
      case Parser.Kind.Migration => Parser.migration(text).void
      case Parser.Kind.Process   => Parser.parse(text).void
    parsed.flatMap: _ =>
      val original = tokens(text)
      val output   = layout(original)
      Either.cond(
        original.map(_.getText) == tokens(output).map(_.getText),
        output,
        List(Problem("V501", Position(1, 1), "Formatting would alter the token stream."))
      )

  private def tokens(text: String): List[Token] =
    new VowLexer(CharStreams.fromString(text)).getAllTokens.asScala.toList

  private val tightBefore = Set(",", ".", "..", ")", "]", ":")
  private val tightAfter  = Set(".", "..", "(", "[")
  private val types       = Set("decimal", "Int", "optional", "sequence")
  private val continued   = Set("|", "->", "and", "when", "else", "emit", "compensate")

  private def layout(input: List[Token]): String =
    val output = new StringBuilder
    val _ = input.foldLeft(("", 0, 0)): (acc, t) =>
      val (prior, line, depth) = acc
      val item                 = t.getText
      val start                = if item == "}" then depth - 1 else depth
      val newline = t.getLine > line || (item == "}" && prior != "{") ||
        (prior == "{" && item != "}" && t.getType != VowLexer.COMMENT)
      val index = prior == "finished" || prior == "deadlock" || prior.headOption.exists(_.isUpper)
      val compact =
        tightBefore(item) || tightAfter(prior) || (item == "[" && (types(prior) || index)) ||
          (item == "(" && prior.headOption.exists(_.isUpper)) || (prior == "{" && item == "}")
      if newline then
        val extra = if continued(item) then 1 else 0
        if line > 0 then
          val _ = output.append(if t.getLine - line > 1 then "\n\n" else "\n")
        val _ = output.append("  " * (start + extra))
      else if !compact then
        val _ = output.append(" ")
      val _ = output.append(item)
      (item, t.getLine, if item == "{" then depth + 1 else start)
    output.result()
