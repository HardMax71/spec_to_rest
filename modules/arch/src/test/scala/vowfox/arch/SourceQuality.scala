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
  private val MinTokens = 75

  final private case class Block(path: String, tokens: Vector[String], pos: Position)
      extends SimilarityInput[String]:
    override def at(index: Int): String =
      tokens(index)

    override def length(): Int =
      tokens.length

    def location: String =
      s"${path}:${pos.startLine + 1}:${pos.startColumn + 1}-${pos.endLine + 1}:${pos.endColumn + 1}"

    def disjoint(other: Block): Boolean =
      path != other.path || pos.end <= other.pos.start || other.pos.end <= pos.start

  private def inspect(path: String, text: String): (List[String], List[Block]) =
    given Dialect = dialects.Scala3
    val source    = Input.VirtualFile(path, text).parse[Source].get

    def significant(tree: Tree): Vector[Token] =
      tree.tokens.iterator.filterNot {
        case _: Token.Trivia => true
        case _               => false
      }.toVector

    def definition(tree: Tree, mods: List[Mod]): Option[String] =
      val tokens = significant(tree)
      val start  = mods.lastOption.fold(tree.pos.start)(_.pos.end)
      val line =
        tokens.collectFirst { case d: Token.KwDef if d.pos.start >= start => d.pos.startLine }
      line.filter(_ == tokens.last.pos.endLine).map: index =>
        s"$path:${index + 1} move the method body to the next line"

    val issues = TreeOps.collect(source) {
      case d: Defn.Def       => definition(d, d.mods)
      case d: Ctor.Secondary => definition(d, d.mods)
      case selection: Term.Select if selection.name.value.matches("_[1-9][0-9]*") =>
        val field = selection.name
        Some(
          s"$path:${field.pos.startLine + 1} replace .${field.value} with a named field or destructure the tuple"
        )
    }.flatten
    val bodies = TreeOps.collect(source) {
      case d: Defn.Def   => d.body
      case b: Term.Block => b
    }.distinctBy(_.pos)
    val blocks = bodies.filter(b => b.pos.endLine - b.pos.startLine + 1 >= MinLines).map: b =>
      Block(path, significant(b).map(_.text), b.pos)
    (issues, blocks.filter(_.length() >= MinTokens))

  private def similar(blocks: Vector[Block]): Vector[String] =
    val sorted = blocks.sortBy(_.length())
    sorted.indices.toVector.flatMap: index =>
      val left   = sorted(index)
      val length = left.length()
      // Strictly above 4/5 means 5 * edits < length, with no floating point rounding.
      val limit    = (length - 1) / 5
      val distance = new LevenshteinDistance(limit)
      sorted.view.take(index).reverseIterator
        .takeWhile(b => length - b.length() <= limit)
        .filter(left.disjoint)
        .flatMap: right =>
          val edits = distance.apply(left, right).nn.intValue()
          Option.when(edits >= 0):
            val score = f"${1.0 - edits.toDouble / length}%.4f"
            s"${left.location} and ${right.location} similarity $score ($edits edits in $length tokens)"

  def findings(files: Vector[(String, String)]): Vector[String] =
    require(files.nonEmpty, "No Scala sources found")
    val (issues, blocks) = files.map(inspect).unzip
    issues.flatten ++ similar(blocks.flatten)

  private def scan(root: Path): Vector[String] =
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
    findings(files.sortBy((path, _) => path))

  def main(args: Array[String]): Unit =
    if args.nonEmpty then sys.error("Usage: sourceQuality")
    val errors = scan(Path.of("."))
    errors.foreach(System.err.println)
    if errors.nonEmpty then
      sys.error(s"Scala source quality check failed with ${errors.size} findings")
    println("No numbered tuple reads, one-line definitions or duplicate Scala blocks found")
