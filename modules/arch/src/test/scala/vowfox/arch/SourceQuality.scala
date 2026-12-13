package vowfox.arch

import org.apache.commons.text.similarity.LevenshteinDistance
import org.apache.commons.text.similarity.SimilarityInput

import java.nio.file.Files
import java.nio.file.Path
import scala.jdk.CollectionConverters.*
import scala.meta.Ctor
import scala.meta.Defn
import scala.meta.Dialect
import scala.meta.Input
import scala.meta.Mod
import scala.meta.Position
import scala.meta.Source
import scala.meta.Term
import scala.meta.Tree
import scala.meta.XtensionParseInputLike
import scala.meta.contrib.TreeOps
import scala.meta.dialects
import scala.meta.tokens.Token
import scala.util.Using

object SourceQuality:
  private val MinLines  = 5
  private val MinTokens = 100

  final case class Content(path: String, tokens: Vector[String]) extends SimilarityInput[String]:
    override def at(index: Int): String =
      tokens(index)

    override def length(): Int =
      tokens.length

  final case class Finding(key: Set[Content], message: String)

  final private case class Block(content: Content, pos: Position):
    def location: String =
      s"${content.path}:${pos.startLine + 1}:${pos.startColumn + 1}-${pos.endLine + 1}:${pos.endColumn + 1}"

    def disjoint(other: Block): Boolean =
      content.path != other.content.path || pos.end <= other.pos.start || other.pos.end <= pos.start

  private def inspect(path: String, text: String): (List[Finding], List[Block]) =
    given Dialect = dialects.Scala3
    val source    = Input.VirtualFile(path, text).parse[Source].get

    def significant(tree: Tree): Vector[Token] =
      tree.tokens.iterator.filterNot {
        case _: Token.Trivia => true
        case _               => false
      }.toVector

    def definition(tree: Tree, mods: List[Mod]): Option[Finding] =
      val tokens = significant(tree)
      val start  = mods.lastOption.fold(tree.pos.start)(_.pos.end)
      val line =
        tokens.collectFirst { case d: Token.KwDef if d.pos.start >= start => d.pos.startLine }
      line.filter(_ == tokens.last.pos.endLine).map: index =>
        Finding(
          Set(Content(path, tokens.map(_.text))),
          s"$path:${index + 1} move the method body to the next line"
        )

    val definitions = TreeOps.collect(source) {
      case d: Defn.Def       => definition(d, d.mods)
      case d: Ctor.Secondary => definition(d, d.mods)
    }.flatten
    val bodies = TreeOps.collect(source) {
      case d: Defn.Def   => d.body
      case b: Term.Block => b
    }.distinctBy(_.pos)
    val blocks = bodies.filter(b => b.pos.endLine - b.pos.startLine + 1 >= MinLines).map: b =>
      Block(Content(path, significant(b).map(_.text)), b.pos)
    (definitions, blocks.filter(_.content.length() >= MinTokens))

  private def similar(blocks: Vector[Block]): Vector[Finding] =
    val sorted = blocks.sortBy(_.content.length())
    sorted.indices.toVector.flatMap: index =>
      val left   = sorted(index)
      val length = left.content.length()
      // Strictly above 4/5 means 5 * edits < length, with no floating point rounding.
      val limit    = (length - 1) / 5
      val distance = new LevenshteinDistance(limit)
      sorted.view.take(index).reverseIterator
        .takeWhile(b => length - b.content.length() <= limit)
        .filter(left.disjoint)
        .flatMap: right =>
          val edits = distance.apply(left.content, right.content).nn.intValue()
          Option.when(edits >= 0):
            val score = f"${1.0 - edits.toDouble / length}%.4f"
            Finding(
              Set(left.content, right.content),
              s"${left.location} and ${right.location} similarity $score ($edits edits in $length tokens)"
            )

  def findings(files: Vector[(String, String)]): Vector[Finding] =
    require(files.nonEmpty, "No Scala sources found")
    val (definitions, blocks) = files.map(inspect).unzip
    definitions.flatten ++ similar(blocks.flatten)

  def introduced(current: Vector[Finding], previous: Vector[Finding]): Vector[Finding] =
    val counts = previous.groupMapReduce(_.key)(_ => 1)(_ + _)
    current.groupBy(_.key).iterator.flatMap { case (key, matches) =>
      matches.drop(counts.getOrElse(key, 0))
    }.toVector.sortBy(_.message)

  private def scan(root: Path): Vector[Finding] =
    val modules = Using.resource(Files.list(root.resolve("modules")))(_.iterator().asScala.toVector)
    val files =
      for
        module <- modules
        scope  <- Vector("main", "test")
        src     = module.resolve(s"src/$scope/scala")
        if Files.isDirectory(src)
        path <- Using.resource(Files.walk(src))(_.iterator().asScala.toVector)
        if path.toString.endsWith(".scala") && Files.isRegularFile(path)
        relative = root.relativize(path)
        if !relative.iterator().asScala.exists(_.toString == "generated")
      yield relative.toString -> Files.readString(path)
    findings(files.sortBy(_._1))

  def main(args: Array[String]): Unit =
    val current = scan(Path.of("."))
    val errors = args.toList match
      case Nil             => current
      case baseline :: Nil => introduced(current, scan(Path.of(baseline)))
      case _               => sys.error("Usage: sourceQuality [base directory]")
    println(s"${current.size} findings in total, ${errors.size} to fix")
    errors.foreach(e => System.err.println(e.message))
    if errors.nonEmpty then sys.error("Scala source quality check failed")
