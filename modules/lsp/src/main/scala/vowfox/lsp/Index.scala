package vowfox.lsp

import org.antlr.v4.runtime.ParserRuleContext
import org.antlr.v4.runtime.Token
import org.antlr.v4.runtime.tree.ParseTree
import org.antlr.v4.runtime.tree.TerminalNode
import org.eclipse.lsp4j.Location
import org.eclipse.lsp4j.Position
import org.eclipse.lsp4j.Range
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.parser.generated.SpecLexer
import vowfox.parser.generated.SpecParser.*

final private[lsp] class Source(text: String):
  private val lines = text.split("\n", -1).toVector.map(_.stripSuffix("\r"))

  // ANTLR counts Unicode code points. LSP defaults to UTF-16 code units.
  private def position(line: Int, column: Int): Position =
    val row = (line - 1).max(0).min(lines.length - 1)
    val raw = lines(row)
    val end = column.max(0).min(raw.codePointCount(0, raw.length))
    new Position(row, raw.offsetByCodePoints(0, end))

  def range(span: Option[span_t]): Range =
    span match
      case Some(SpanT(sl, sc, el, ec)) =>
        val last = if sl == el && sc == ec then ec + 1 else ec
        new Range(position(sl.toInt, sc.toInt), position(el.toInt, last.toInt))
      case None => new Range(position(1, 0), position(1, 1))

  def token(t: Token): Range =
    val col = t.getCharPositionInLine
    new Range(position(t.getLine, col), position(t.getLine, col + t.getText.length))

  def scope(ctx: ParserRuleContext): Option[Range] =
    for
      first <- Option(ctx.getStart)
      last  <- Option(ctx.getStop)
    yield new Range(token(first).getStart, token(last).getEnd)

  def description(kind: String, t: Token): String =
    val line = lines.lift(t.getLine - 1).getOrElse("").trim
    s"$kind ${t.getText}\n${line.take(200)}"

final private[lsp] case class Declaration(
    name: String,
    detail: String,
    target: Location,
    local: Option[Range],
    member: Boolean,
    root: Boolean
)

final private[lsp] case class Reference(name: String, range: Range, member: Boolean)

final private[lsp] case class Index(symbols: List[Declaration], uses: List[Reference]):
  private def inside(at: Position, r: Range): Boolean =
    def before(a: Position, b: Position): Boolean =
      a.getLine < b.getLine || (a.getLine == b.getLine && a.getCharacter < b.getCharacter)
    !before(at, r.getStart) && before(at, r.getEnd)

  def visible(at: Position): List[Declaration] =
    symbols.filter(d => d.local.forall(r => d.root && inside(at, r)))

  def resolve(at: Position): Option[(Reference, Declaration)] =
    uses.find(u => inside(at, u.range)).flatMap: ref =>
      val named    = symbols.filter(_.name == ref.name)
      val declared = named.filter(d => d.local.forall(r => d.root && inside(at, r)))
      val local    = declared.filter(_.local.nonEmpty)
      val matches = if ref.member then named.filter(_.member)
      else if local.nonEmpty then local
      else declared.filterNot(_.member)
      matches match
        case one :: Nil => Some(ref -> one)
        case _          => None

private[lsp] object Index:
  val empty: Index = Index(Nil, Nil)
  private val exported = Set(
    RULE_entityDecl,
    RULE_enumDecl,
    RULE_enumValue,
    RULE_typeAlias,
    RULE_functionDecl,
    RULE_predicateDecl
  )
  private val public = Map(
    RULE_entityDecl         -> "entity",
    RULE_enumDecl           -> "enum",
    RULE_enumValue          -> "variant",
    RULE_typeAlias          -> "type",
    RULE_functionDecl       -> "function",
    RULE_predicateDecl      -> "predicate",
    RULE_stateField         -> "state",
    RULE_operationDecl      -> "operation",
    RULE_serviceDecl        -> "service",
    RULE_transitionDecl     -> "transition",
    RULE_temporalDecl       -> "temporal",
    RULE_factDecl           -> "fact",
    RULE_invariantDecl      -> "invariant",
    RULE_securitySchemeDecl -> "scheme"
  )
  private val containers =
    Set(RULE_functionDecl, RULE_predicateDecl, RULE_operationDecl, RULE_entityDecl)
  private val locals = Map(RULE_param -> "parameter", RULE_fieldDecl -> "field")

  def build(source: Source, uri: String, tree: SpecFileContext, root: Boolean): Index =
    val names      = List.newBuilder[Declaration]
    val references = List.newBuilder[Reference]
    def collect(node: ParseTree, parents: List[ParserRuleContext]): Unit =
      node match
        case leaf: TerminalNode =>
          val token = leaf.getSymbol
          val lower = parents.headOption.exists(_.getRuleIndex == RULE_lowerIdent)
          if token.getTokenIndex >= 0 && (lower || token.getType == SpecLexer.UPPER_IDENT) then
            val chain = if lower then parents.drop(1) else parents
            chain.headOption.foreach: ctx =>
              val rule = ctx.getRuleIndex
              val at   = source.token(token)
              val member = ctx match
                case _: FieldAccessExprContext | _: FieldAssignContext => true
                case _                                                 => false
              if root then references += Reference(token.getText, at, member)
              // Token indexes include hidden whitespace and comments. Only the
              // first two syntax children can introduce a declaration name.
              val nameNode: ParseTree = if lower then leaf.getParent else leaf
              val firstName =
                (0 until ctx.getChildCount.min(2)).exists(i => ctx.getChild(i) eq nameNode)
              val allowed = root || exported(rule) || rule == RULE_fieldDecl
              if firstName && allowed then
                val scope = if locals.contains(rule) then
                  chain.find(c => containers(c.getRuleIndex)).flatMap(source.scope)
                else None
                val kind = public.get(rule).orElse(locals.get(rule))
                kind.foreach: label =>
                  if root || !locals.contains(rule) || rule == RULE_fieldDecl then
                    names += Declaration(
                      token.getText,
                      source.description(label, token),
                      new Location(uri, at),
                      scope,
                      rule == RULE_fieldDecl,
                      root
                    )
        case ctx: ParserRuleContext =>
          (0 until ctx.getChildCount).foreach(i => collect(ctx.getChild(i), ctx :: parents))
        case _ => ()
    collect(tree, Nil)
    Index(names.result(), references.result())
