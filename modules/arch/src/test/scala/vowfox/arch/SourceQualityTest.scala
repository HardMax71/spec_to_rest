package vowfox.arch

import cats.effect.IO
import munit.CatsEffectSuite

import scala.meta.parsers.ParseException

class SourceQualityTest extends CatsEffectSuite:

  private def inspect(text: String): Vector[SourceQuality.Finding] =
    SourceQuality.findings(Vector("Sample.scala" -> text))

  test("the line of the def keyword counts independently of annotations and enclosing scopes"):
    IO:
      val code = """trait Sample:
                   |  def abstractMember(x: Int): Int
                   |  @deprecated("sample", "1")
                   |  private def short(x: Int = 0): Int = x
                   |  def enclosing: Int =
                   |    def local: Int = 1
                   |    local
                   |  extension (x: Int)
                   |    def twice: Int = x * 2
                   |  inline def id(inline x: Int): Int = x
                   |  override def toString: String = "def fake = true"
                   |class Example(x: Int):
                   |  def this() = this(0)
                   |""".stripMargin
      inspect(code).map(_.message.split(" ")(0)).toList
    .assertEquals(List(4, 6, 9, 10, 11, 13).map(i => s"Sample.scala:$i"))

  test("a local def inside an annotation cannot hide the method on the next line"):
    IO:
      val code = """@example({ def local = true; local })
                   |def exposed: Int = 0
                   |""".stripMargin
      inspect(code).size
    .assertEquals(2)

  test("multiline signatures, lambdas, comments and quoted def text stay legal"):
    IO:
      val code = """object Sample:
                   |  // def fake = true
                   |  val next = (x: Int) => x + 1
                   |  def wrapped(
                   |      x: Int
                   |  ): Int = x
                   |  def text: String =
                   |    "def falsePositive = 1"
                   |""".stripMargin
      inspect(code).isEmpty
    .assertEquals(true)

  private def method(name: String, edits: Int): String =
    // The block has 100 tokens. Each changed integer contributes one edit.
    val values = (1 to 24).map(i => s"    val x$i = ${if i <= edits then i + 100 else i}")
    s"def $name: Int = {\n${values.mkString("\n")}\n    -x24\n}\n"

  List((0, 1), (19, 1), (20, 0), (21, 0)).foreach: (edits, expected) =>
    test(s"strict threshold with $edits edits per hundred tokens across files"):
      IO:
        val left  = "Left.scala"  -> method("first", 0)
        val right = "Right.scala" -> method("second", edits).replace("val", "/* changed */ val")
        SourceQuality.findings(Vector(left, right)).size
      .assertEquals(expected)

  test("small bodies are excluded and a body never matches itself or a nested part"):
    IO:
      val small  = method("first", 0).replace("    val x1 = 1\n", "")
      val nested = s"def outer: Int = {\n${method("inner", 0)}  inner\n}\n"
      (inspect(small + small.replace("first", "second")).size, inspect(nested).size)
    .assertEquals((0, 0))

  test("block expressions count even without a surrounding method"):
    IO:
      val vals = (method("first", 0) + method("second", 0)).replace("def ", "val ")
      inspect(vals).size
    .assertEquals(1)

  test("a moved block keeps its baseline but a new copy or changed tokens fail"):
    IO:
      val pair    = method("first", 0) + method("second", 0)
      val before  = inspect(pair)
      val moved   = inspect("// shifted\n" + pair)
      val changed = inspect(method("first", 1) + method("second", 0))
      val third   = inspect(pair + method("third", 0))
      List(moved, changed, third).map(now => SourceQuality.introduced(now, before).size)
    .assertEquals(List(0, 1, 2))

  test("a removed one-liner cannot compensate for a new one"):
    IO:
      val old = inspect("def before = 1")
      val now = inspect("def after = 1")
      SourceQuality.introduced(now, old).size
    .assertEquals(1)

  test("an unparseable input cannot silently pass"):
    IO(inspect("class Bad { def x: Unit = }")).intercept[ParseException].void
