package vowfox.parser

import cats.effect.IO
import org.antlr.v4.runtime.BaseErrorListener
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.RecognitionException
import org.antlr.v4.runtime.Recognizer
import vowfox.ir.ParseError
import vowfox.ir.VerifyError
import vowfox.parser.generated.SpecLexer
import vowfox.parser.generated.SpecParser

final case class ParseResult(tree: SpecParser.SpecFileContext, errors: List[ParseError])

object Parse:

  private[parser] def parseSpecCore(input: String): Either[VerifyError.Parse, ParseResult] =
    val result = recovering(input)
    if result.errors.isEmpty then Right(result) else Left(VerifyError.Parse(result.errors))

  private[parser] def recovering(input: String): ParseResult =
    val chars  = CharStreams.fromString(input)
    val lexer  = new SpecLexer(chars)
    val tokens = new CommonTokenStream(lexer)
    val parser = new SpecParser(tokens)

    val errors = scala.collection.mutable.ListBuffer.empty[ParseError]
    val listener: BaseErrorListener = new BaseErrorListener:
      override def syntaxError(
          recognizer: Recognizer[?, ?],
          offendingSymbol: Any,
          line: Int,
          column: Int,
          msg: String,
          e: RecognitionException
      ): Unit =
        errors += ParseError(line, column, msg)

    lexer.removeErrorListeners()
    parser.removeErrorListeners()
    lexer.addErrorListener(listener)
    parser.addErrorListener(listener)

    val tree = parser.specFile()
    ParseResult(tree, errors.toList)

  def parseSpec(input: String): IO[Either[VerifyError.Parse, ParseResult]] =
    IO.delay(parseSpecCore(input))
