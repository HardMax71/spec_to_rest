package vow.syntax

import org.antlr.v4.runtime.BaseErrorListener
import org.antlr.v4.runtime.CharStreams
import org.antlr.v4.runtime.CommonTokenStream
import org.antlr.v4.runtime.RecognitionException
import org.antlr.v4.runtime.Recognizer
import org.antlr.v4.runtime.Token
import vow.Name
import vow.Position
import vow.Problem
import vow.Source
import vow.syntax.generated.VowLexer
import vow.syntax.generated.VowParser

import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat
import scala.jdk.CollectionConverters.*
import scala.language.unsafeNulls

object Parser:
  enum Kind derives CanEqual:
    case Process, Library, Flow, Migration, Events

  private def readAll[A, B](nodes: java.util.List[A])(readNode: A => B): List[B] =
    nodes.asScala.iterator.map(readNode).toList

  private def words(text: String): Vector[String] =
    val lexer = new VowLexer(CharStreams.fromString(text))
    lexer.removeErrorListeners()
    lexer.getAllTokens.asScala.iterator.filter(_.getChannel == Token.DEFAULT_CHANNEL).map(_.getText).toVector

  def kind(text: String): Kind =
    val tokens = words(text)
    tokens.headOption match
      case Some("edition") =>
        if tokens.lift(2).contains("flow") then Kind.Flow
        else
          val version = tokens.indexOf("version")
          if version >= 0 && tokens.lift(version + 2).contains("->") then Kind.Migration
          else if version >= 0 && !tokens.contains("process") && tokens.size > version + 2 then
            Kind.Library
          else Kind.Process
      case Some(first)
          if first == "in" || first == "history" || first.headOption.exists(_.isUpper) =>
        Kind.Events
      case _ => Kind.Process

  def fingerprint(text: String): String =
    digest(words(text).mkString("\n"))

  def digest(text: String): String =
    val bytes = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8))
    HexFormat.of().formatHex(bytes)

  def parse(text: String): Either[List[Problem], Source.File] =
    val limit = 96
    val deeplyNested = text.count(_ == '{') > limit && words(text).iterator.scanLeft(0) {
      case (depth, "{") => depth + 1
      case (depth, "}") => depth - 1
      case (depth, _)   => depth
    }.exists(_ > limit)
    if deeplyNested then
      Left(List(Problem(
        "V154",
        Position(1, 1),
        s"Use at most $limit nested blocks. Split this policy into simpler decisions."
      )))
    else decode(text)(_.unit())(read(_, digest(text)))

  def library(text: String): Either[List[Problem], Source.Library] =
    decode(text)(_.library()): tree =>
      declarations(tree.header(), tree.declaration().asScala.toList, digest(text))

  def events(text: String): Either[List[Problem], Source.Trace] =
    decode(text, eventsOnly = true)(_.events())(tree =>
      trace(tree.trace(), tree.posting().asScala.toList)
    )

  private def trace(
      tree: VowParser.TraceContext,
      posts: List[VowParser.PostingContext]
  ): Source.Trace =
    if posts.isEmpty then
      val entries = readAll(tree.entry()): step =>
        Source.Entry(effect(step.effect()), Option(step.result()).map(result))
      Source.Trace(Option(tree.value()).map(value), entries)
    else
      val entries = posts.map: step =>
        val command = Option(step.effect()) match
          case Some(input) => Source.Command.Receive(effect(input))
          case None =>
            val actor = name(step.actor)
            Option(step.target) match
              case None => Source.Command.Amend(actor, name(step.amount))
              case Some(receipt) => Option(step.amount) match
                  case Some(amount) => Source.Command.Correct(actor, name(receipt), name(amount))
                  case None         => Source.Command.Reverse(actor, name(receipt))
        Source.Post(name(step.id), name(step.revision), command, Option(step.result()).map(result))
      Source.Trace(None, Nil, entries)

  private def injection(e: VowParser.InjectionContext): Source.Injection =
    Source.Injection(name(e.actor), effect(e.effect()))

  def delivery(text: String): Either[List[Problem], Source.Injection] =
    decode(text)(_.delivery())(tree => injection(tree.injection()))

  def network(text: String): Either[List[Problem], Source.Network] =
    val tokens = words(text)
    val terms =
      tokens.indices.filter(i => tokens(i) == "check" && !tokens.lift(i + 1).contains("="))
    val excessive = terms.zip(terms.drop(1) :+ tokens.size).exists: (i, j) =>
      val expr = tokens.slice(i, j)
      expr.size > 512 || expr.count(w => w == "(" || w == "not") > 96
    if excessive then
      Left(List(Problem("V412", Position(1, 1), "Split this query into shorter properties.")))
    else
      decode(text)(_.network()): tree =>
        val actors = tree.participant().asScala.iterator.flatMap: p =>
          val file    = name(p.file)
          val aliases = readAll(p.aliases)(name)
          val finish  = readAll(p.states)(name)
          (if aliases.isEmpty then List(file) else aliases).map(id =>
            Source.Participant(file, id, finish)
          )
        .toList
        val assertions = readAll(tree.assertion()): a =>
          val count = Option(a.count).map(name)
          val query = a.proposition()
          val raw = query.getStart.getInputStream.getText(new org.antlr.v4.runtime.misc.Interval(
            query.getStart.getStartIndex,
            query.getStop.getStopIndex
          ))
          val label =
            count.fold("check ")(n => s"check ${n.text} cases ") + words(raw).mkString(" ").replace(
              " . ",
              "."
            ).replace(" [ ", "[").replace(" ]", "]").replace("( ", "(").replace(" )", ")").replace(
              " ,",
              ","
            )
          Source.Assertion(count, proposition(query), label)
        val links = readAll(tree.connection()): c =>
          Source.Link(name(c.sender), event(c.output), name(c.receiver), event(c.input))
        def stateRef(ref: VowParser.EventNameContext): Source.StateRef =
          Source.StateRef(name(ref.getStart), name(ref.getStop))
        val forbidden = readAll(tree.constraint()): c =>
          readAll(c.eventName())(stateRef)
        val capacities = readAll(tree.capacity()): c =>
          Source.Capacity(
            name(c.name),
            name(c.size),
            readAll(c.eventName())(stateRef)
          )
        val inlets =
          readAll(tree.inlet())(i => Source.Inlet(name(i.actor), event(i.eventName())))
        val offers = readAll(tree.sample())(s => injection(s.injection()))
        Source.Network(
          name(tree.edition),
          name(tree.name),
          actors,
          links,
          forbidden,
          capacities,
          inlets,
          offers,
          assertions
        )

  def temporal(text: String): Either[List[Problem], Source.Formula] =
    if text.length > 4096 || text.count(_ == '(') + "\\bnot\\b".r.findAllIn(text).size > 96 then
      Left(List(Problem("V412", Position(1, 1), "Split this query into shorter properties.")))
    else decode(text, query = true)(_.temporal())(t => proposition(t.proposition()))

  private def proposition(p: VowParser.PropositionContext): Source.Formula =
    def primary(a: VowParser.PrimaryContext): Source.Formula =
      if Option(a.neg).isDefined then Source.Formula(name(a.neg), List(primary(a.nested)))
      else if Option(a.group).isDefined then proposition(a.group)
      else if Option(a.call).isDefined then
        Source.Formula(
          name(a.call),
          proposition(a.first) :: Option(a.second).map(proposition).toList
        )
      else
        val term = Option(a.flag).fold(event(a.eventName()))(name)
        Source.Formula(term, index = Option(a.index).map(name))
    def combine(terms: List[Source.Formula], ops: List[Token]): Source.Formula =
      terms.tail.zip(ops).foldLeft(terms.head):
        case (acc, (term, op)) => Source.Formula(name(op), List(acc, term))
    def either(d: VowParser.DisjunctionContext): Source.Formula =
      val terms = readAll(d.conjunction()): c =>
        combine(readAll(c.primary())(primary), c.ops.asScala.toList)
      combine(terms, d.ops.asScala.toList)
    val left = either(p.left)
    Option(p.op).fold(left)(op => Source.Formula(name(op), List(left, either(p.right))))

  def migration(text: String): Either[List[Problem], Source.Migration] =
    decode(text)(_.migration()): tree =>
      val mappings = readAll(tree.mapping()): rule =>
        Option(rule.direction) match
          case None =>
            Source.Mapping(Source.Group.State, pattern(rule.pattern()), value(rule.value()))
          case Some(direction) =>
            val group =
              if direction.getText == "source" then Source.Group.Input else Source.Group.Request
            Source.Mapping(group, incoming(rule.incoming()), effect(rule.effect()))
      Source.Migration(
        name(tree.edition),
        path(tree.path()),
        name(tree.previous),
        name(tree.current),
        name(tree.name),
        mappings,
        digest(text)
      )

  private def expected(parser: VowParser): String =
    def readable(token: Int): String =
      token match
        case Token.EOF                          => "the end of the file"
        case VowParser.NAME                     => "a name starting with an uppercase letter"
        case VowParser.LOCAL                    => "a lowercase name"
        case VowParser.NAT                      => "a whole number"
        case VowParser.FIXED                    => "a decimal number"
        case VowParser.MILLIS                   => "a time such as 500ms"
        case VowParser.SYMBOL | VowParser.EXACT => "an identifier such as \"blue-12\""
        case VowParser.OP                       => "a comparison such as == or <"
        case _                                  => parser.getVocabulary.getDisplayName(token)
    val tokens = parser.getExpectedTokens.toArray
    if tokens.length > 5 then
      if tokens.contains(VowParser.LOCAL) && tokens.contains(VowParser.NAT) then
        "Expected a field name or a value here."
      else if tokens.contains(VowParser.LOCAL) then "Expected a lowercase name here."
      else "Unexpected input here."
    else
      val options = tokens.toList.map(readable)
      val choices = options match
        case Nil         => "more input"
        case only :: Nil => only
        case _           => options.init.mkString(", ") + " or " + options.last
      s"Expected $choices here."

  private def decode[A, B](
      text: String,
      eventsOnly: Boolean = false,
      query: Boolean = false
  )(parseTree: VowParser => A)(build: A => B): Either[List[Problem], B] =
    val errors = List.newBuilder[Problem]
    val listener = new BaseErrorListener:
      override def syntaxError(
          recognizer: Recognizer[?, ?],
          offendingSymbol: Any,
          line: Int,
          column: Int,
          msg: String,
          e: RecognitionException
      ): Unit =
        val hint =
          if query then "Use a state such as Actor.Ready or a property such as AF(finished)."
          else if eventsOnly then
            "Use an optional 'in State(...)' followed by one or more Port.Event(...) entries."
          else if msg.contains("otherwise") then "Declare an explicit 'otherwise reject Reason'."
          else if line == 1 then "Start with 'edition 1' and a versioned module."
          else "Check the spelling and delimiters around this token."
        val message = recognizer match
          case parser: VowParser => expected(parser)
          case _                 => "Unexpected character."
        val _ = errors += Problem("V001", Position(line, column + 1), message, hint)

    val lexer  = new VowLexer(CharStreams.fromString(text))
    val parser = new VowParser(new CommonTokenStream(lexer))
    lexer.removeErrorListeners()
    lexer.addErrorListener(listener)
    parser.removeErrorListeners()
    parser.addErrorListener(listener)
    val tree   = parseTree(parser)
    val issues = errors.result()
    Either.cond(issues.isEmpty, build(tree), issues)

  private def path(p: VowParser.PathContext): Name =
    name(p.getStart).copy(text = p.getText)

  private def name(token: Token): Name =
    Name(token.getText, Position(token.getLine, token.getCharPositionInLine + 1))

  private def declarations(
      header: VowParser.HeaderContext,
      entries: List[VowParser.DeclarationContext],
      hash: String
  ): Source.Library =
    val imports = readAll(header.inclusion()): ref =>
      val items = readAll(ref.selection()): item =>
        Source.Selection(name(item.member), name(Option(item.alias).getOrElse(item.member)))
      Source.Import(path(ref.path()), name(ref.revision), items)
    val (ports, domains) = entries.partition(d => Option(d.direction).isDefined)
    val types = domains.map: d =>
      val definition = Option(d.choice()) match
        case Some(options) =>
          val members = readAll(options.NAME())(t => name(t.getSymbol))
          if Option(d.size).nonEmpty || Option(d.maybe).isDefined then
            Source.Definition.Series(members, Option(d.size).map(name))
          else Source.Definition.Choice(members)
        case None if Option(d.lower).isDefined =>
          Source.Definition.Fixed(name(d.lower), name(d.upper))
        case None if Option(d.instant).isDefined => Source.Definition.Instant
        case None =>
          Option(d.low).fold[Source.Definition](Source.Definition.Key)(lo =>
            Source.Definition.Range(name(lo), name(d.high))
          )
      Source.Domain(name(d.NAME().getSymbol), definition)
    val channels = ports.map: d =>
      Source.Port(
        name(d.NAME().getSymbol),
        d.direction.getText == "source",
        readAll(d.variant())(variant)
      )
    Source.Library(
      name(header.edition),
      path(header.path()),
      name(header.revision),
      imports,
      types,
      channels,
      hash
    )

  private def read(tree: VowParser.UnitContext, hash: String): Source.File =
    val p       = tree.process()
    val content = declarations(tree.header(), tree.declaration().asScala.toList, hash)
    val blocks = readAll(p.block()): b =>
      val single  = readAll(b.handler())(handler)
      val grouped = readAll(b.decision())(group(_, name(p.fallback)))
      Source.Block(
        pattern(b.pattern(0)),
        single,
        b.pattern().asScala.iterator.drop(1).map(pattern).toList,
        grouped
      )
    Source.File(
      content.edition,
      content.module,
      content.version,
      content.domains,
      content.ports,
      name(p.name),
      name(p.key),
      readAll(p.variant())(variant),
      Source.Handler(incoming(p.incoming()), Nil, move(p.move()), None, false),
      blocks,
      name(p.fallback),
      readAll(tree.example()) { e =>
        val fixtures = e.fixture().asScala.iterator.flatMap: declaration =>
          val term = name(Option(declaration.typeName).getOrElse(declaration.time))
          declaration.local().asScala.iterator.map(n => Source.Fixture(name(n.getStart), term))
        .toList
        Source.Example(
          name(e.NAME().getSymbol),
          trace(e.trace(), e.posting().asScala.toList).copy(fixtures = fixtures)
        )
      },
      hash,
      content.imports,
      readAll(tree.commitment())(commitment),
      Option(tree.journal()).map(j =>
        Source.Journal(
          name(j.duty),
          name(j.key),
          name(j.amender),
          name(j.corrector),
          name(j.reverser)
        )
      ),
      readAll(p.field())(field),
      readAll(tree.policy()): rule =>
        Source.Policy(
          name(rule.local().getStart),
          readAll(rule.field())(field),
          name(rule.output),
          selection(rule.selectionTree())
        )
    )

  private def event(ref: VowParser.EventNameContext): Name =
    name(ref.getStart).copy(text = ref.getText)

  private def commitment(c: VowParser.CommitmentContext): Source.Commitment =
    Source.Commitment(
      name(c.name),
      Option(c.origin).map(name),
      event(c.trigger),
      readAll(c.local())(t => name(t.getStart)),
      readAll(c.states)(name),
      event(c.receipt),
      Option(c.deadline()).map(d =>
        Source.Deadline(
          name(d.due.getStart),
          d.boundary.getText == "inclusive",
          event(d.clock),
          name(d.reading.getStart),
          name(d.expired),
          name(d.stamp.getStart),
          name(d.timely),
          name(d.late)
        )
      ),
      Option(c.partial()).map(p =>
        Source.Partial(event(p.report), name(p.balance.getStart), name(p.total.getStart))
      ),
      Option(c.fulfilled).map(name),
      Option(c.cancellation()).map(r =>
        Source.Cancellation(
          Option(r.origin).map(name),
          event(r.release),
          name(r.target),
          Option(r.compensation()).map(a =>
            Source.Compensation(name(a.name), event(a.proof), name(a.target))
          )
        )
      )
    )

  private def selection(tree: VowParser.SelectionTreeContext): Source.ChoiceTree =
    val arms = readAll(tree.choiceArm()): arm =>
      val target: Name | Source.ChoiceTree = Option(arm.selectionTree()) match
        case Some(child) => selection(child)
        case None        => name(arm.answer)
      Source.Arm(readAll(arm.members)(name), target)
    Source.ChoiceTree(name(tree.local().getStart), arms)

  private def field(f: VowParser.FieldContext): Source.Field =
    Source.Field(name(f.local().getStart), name(f.NAME().getSymbol))

  private def variant(v: VowParser.VariantContext): Source.Variant =
    val fields =
      readAll(v.field())(field)
    Source.Variant(name(v.NAME().getSymbol), fields)

  private def pattern(p: VowParser.PatternContext): Source.Input =
    val entries = readAll(p.binding()): b =>
      Source.Binding(
        name(b.fieldName.getStart),
        name(Option(b.alias).getOrElse(b.fieldName).getStart)
      )
    Source.Pattern(name(p.getStart), entries)

  private def qualified[A](port: Token, item: Source.Pattern[A]): Source.Pattern[A] =
    item.copy(name = name(port).copy(text = port.getText + "." + item.name.text))

  private def incoming(i: VowParser.IncomingContext): Source.Input =
    qualified(i.getStart, pattern(i.pattern()))

  private def handler(h: VowParser.HandlerContext): Source.Handler =
    val tests = readAll(h.condition())(test)
    Source.Handler(
      incoming(h.incoming()),
      tests,
      result(h.main),
      Option(h.other).map(result),
      h.kind.getText == "expect"
    )

  private def group(d: VowParser.DecisionContext, fallback: Name): Source.Decision =
    val correlation = Option(d.correlation())
    val eligibility = Option(d.eligibility()).map: requirement =>
      Source.Requirement(
        readAll(requirement.condition())(test),
        name(requirement.reason)
      )
    def answer(value: VowParser.ResultContext): Source.Answer =
      Source.Answer(name(value.getStart), result(value))
    val answers = Option(d.dispatch()) match
      case Some(selection) =>
        val arms = readAll(selection.answerArm()): arm =>
          Source.Arm(readAll(arm.members)(name), result(arm.result()))
        Source.Answers.Dispatch(
          name(selection.subject.getStart),
          readAll(selection.args)(n => name(n.getStart)),
          arms
        )
      case None => Option(d.direct) match
          case Some(value) => Source.Answers.Direct(answer(value))
          case None =>
            val branches = readAll(d.arm()): arm =>
              Source.Branch(
                name(arm.getStart),
                readAll(arm.condition())(test),
                result(arm.result())
              )
            Source.Answers.Guarded(branches, Option(d.other).map(answer))
    Source.Decision(
      incoming(d.incoming()),
      correlation.fold(List.empty[Name])(clause => readAll(clause.local())(x => name(x.getStart))),
      correlation.flatMap(c => Option(c.reason).map(name)).getOrElse(fallback),
      eligibility,
      answers
    )

  private def result(r: VowParser.ResultContext): Source.Action =
    Option(r.move()).fold[Source.Action](Source.Action.Reject(name(r.NAME().getSymbol)))(move)

  private def effect(e: VowParser.EffectContext): Source.Value =
    qualified(e.NAME().getSymbol, value(e.value()))

  private def move(m: VowParser.MoveContext): Source.Action =
    Source.Action.Move(value(m.value()), readAll(m.effect())(effect))

  private def literal(a: VowParser.AtomContext): Name =
    name(a.getStart).copy(text = a.getText)

  private def test(c: VowParser.ConditionContext): Source.Test =
    Source.Test(literal(c.left), name(c.OP().getSymbol), literal(c.right))

  private def value(v: VowParser.ValueContext): Source.Value =
    val entries = readAll(v.argument()): arg =>
      val field = name(arg.getStart)
      val expression = (Option(arg.operator), Option(arg.condition())) match
        case (Some(op), _) =>
          Source.Expression.Calculate(literal(arg.atom(0)), name(op), literal(arg.rhs))
        case (_, Some(condition)) =>
          Source.Expression.Select(test(condition), literal(arg.yes), literal(arg.no))
        case _ =>
          val exact = Option(arg.SYMBOL()).orElse(Option(arg.EXACT())).map(t => name(t.getSymbol))
          val value = exact.orElse(Option(arg.atom(0)).map(literal)).getOrElse(field)
          Source.Expression.Value(value)
      Source.Binding(field, expression)
    Source.Pattern(name(v.getStart), entries)
