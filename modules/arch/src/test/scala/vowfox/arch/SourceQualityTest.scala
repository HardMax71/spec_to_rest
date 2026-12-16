package vowfox.arch

import cats.effect.IO
import munit.CatsEffectSuite

import scala.meta.parsers.ParseException

class SourceQualityTest extends CatsEffectSuite:

  private def inspect(text: String): Vector[String] =
    SourceQuality.findings(Vector("Sample.scala" -> text))

  test("flag positional reads while allowing named fields, tuple patterns and literal text"):
    IO:
      val code = """val (key, value) = entry
                   |val name = items.map(_.name)
                   |val example = "entry._2" // entry._3
                   |val cost = result._1
                   |val field = items.map(_._12)
                   |""".stripMargin
      inspect(code).map(_.takeWhile(_ != ' ')).toList
    .assertEquals(List("Sample.scala:4", "Sample.scala:5"))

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
      inspect(code).map(_.split(" ")(0)).toList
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
      inspect(code)
    .assertEquals(Vector.empty[String])

  private def method(name: String, edits: Int, count: Int = 24): String =
    // The default block has 100 tokens. Each changed integer contributes one edit.
    val values = (1 to count).map(i => s"    val x$i = ${if i <= edits then i + 100 else i}")
    s"def $name: Int = {\n${values.mkString("\n")}\n    -x$count\n}\n"

  List((0, 1), (19, 1), (20, 0), (21, 0)).foreach: (edits, expected) =>
    test(s"strict threshold with $edits edits per hundred tokens across files"):
      IO:
        val left  = "Left.scala"  -> method("first", 0)
        val right = "Right.scala" -> method("second", edits).replace("val", "/* changed */ val")
        SourceQuality.findings(Vector(left, right)).size
      .assertEquals(expected)

  test("duplicate blocks immediately below and above the 75 token minimum"):
    IO:
      def copies(count: Int): Int =
        inspect(method("first", 0, count) + method("second", 0, count)).size
      assertEquals((copies(17), copies(18)), (0, 1))

  test("a body never matches itself or a nested part"):
    IO:
      val nested = s"def outer: Int = {\n${method("inner", 0)}  inner\n}\n"
      inspect(nested).size
    .assertEquals(0)

  test("block expressions count even without a surrounding method"):
    IO:
      val vals = (method("first", 0) + method("second", 0)).replace("def ", "val ")
      inspect(vals).size
    .assertEquals(1)

  test("all three disjoint copies are compared and report both source locations"):
    IO:
      val errors = inspect(method("first", 0) + method("second", 0) + method("third", 0))
      assertEquals(errors.size, 3)
      errors.foreach: message =>
        assertEquals(message.split("Sample.scala:").length, 3)
        assert(message.contains("similarity 1.0000"), message)

  test("an empty checkout cannot silently pass"):
    IO(SourceQuality.findings(Vector.empty)).intercept[IllegalArgumentException].void

  test("an unparseable input cannot silently pass"):
    IO(inspect("class Bad { def x: Unit = }")).intercept[ParseException].void
