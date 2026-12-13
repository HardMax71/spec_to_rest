package vowfox.dafny

private object StringPredicates:
  private val uri             = """^https?://[^\s\x00-\x1f\x7f]+"""
  private val email           = """^[^@\s]+@[^@\s]+\.[^@\s]+$"""
  private val emailWithSpaces = """^[^@]+@[^@]+\.[^@]+$"""
  private val characterClass  = """\[(\^?)((?:[a-zA-Z0-9](?:-[a-zA-Z0-9])?)+)\]([+*?]?)""".r
  private val interval        = """[a-zA-Z0-9](?:-[a-zA-Z0-9])?""".r

  def body(pattern: String): Option[String] = pattern match
    case `uri` => Some(
        s"""(|s| > 7 && s[..7] == "http://" && ${uriTail(7)})
         |  || (|s| > 8 && s[..8] == "https://" && ${uriTail(8)})""".stripMargin
      )
    case `email`           => Some(emailBody(noSpaces = true))
    case `emailWithSpaces` => Some(emailBody(noSpaces = false))
    case _ =>
      pattern.stripPrefix("^").stripSuffix("$") match
        case characterClass(negated, chars, quantifier) =>
          val ranges = interval.findAllIn(chars).toList
          Option.when(ranges.forall(r => r.head <= r.last)):
            val allowed = ranges.map: r =>
              if r.length == 1 then s"s[i] == '${r.head}'"
              else s"'${r.head}' <= s[i] <= '${r.last}'"
            val test = (if negated.nonEmpty then "!" else "") + allowed.mkString("(", " || ", ")")
            val length = quantifier match
              case "+" => "|s| > 0 && "
              case "*" => ""
              case "?" => "|s| <= 1 && "
              case _   => "|s| == 1 && "
            s"$length(forall i :: 0 <= i < |s| ==> $test)"
        case _ => None

  private val space = "9 <= c <= 13 || c == 32 || c == 133 || c == 160 || c == 5760 || " +
    "8192 <= c <= 8202 || c == 8232 || c == 8233 || c == 8239 || c == 8287 || c == 12288"

  private def uriTail(start: Int): String =
    s"(forall i :: $start <= i < |s| ==> (var c := s[i] as int; c > 32 && c != 127 && !($space)))"

  private def emailBody(noSpaces: Boolean): String =
    val exclude = if noSpaces then s" && (var c := s[i] as int; !($space))" else ""
    s"""exists a, d :: 0 < a < |s| && a + 1 < d < |s| - 1
       |    && s[a] == '@' && s[d] == '.'
       |    && (forall i :: 0 <= i < |s| ==> (i == a || s[i] != '@')$exclude)""".stripMargin
