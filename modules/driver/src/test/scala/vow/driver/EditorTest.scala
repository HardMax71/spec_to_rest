package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.syntax.Format

import java.nio.file.Files
import java.nio.file.Path
import scala.jdk.CollectionConverters.*
import scala.util.Using

class EditorTest extends CatsEffectSuite:
  test("format every fixture twice without changing its tokens"):
    IO.blocking:
      val sources = Using.resource(Files.walk(Path.of("examples"))): stream =>
        stream.iterator().asScala.toList.filter(p =>
          Files.isRegularFile(p) &&
            p.toString.endsWith(".vow")
        )
      sources.foreach: source =>
        val path = source.toString
        val first = Format(Files.readString(source)).fold(
          errors => fail(path + errors.toString),
          identity
        )
        assertEquals(Format(first + "\n"), Right(first), path)

  test("case indices stay attached to their predicates"):
    Samples.read("examples/checkout/instalments.vow").map: source =>
      val result =
        Format(source.replace("Waiting[", "Waiting [")).fold(e => fail(e.toString), identity)
      assert(result.contains("Deposit.Waiting[1]") && result.contains("Balance.Waiting[1]"), result)

  test("formatting keeps comments and guarded replay explains every choice"):
    for
      result <- Main.execute(List("run", "examples/packing/v2.vow", "--explain"))
      text   <- Samples.read("examples/packing/v2.vow")
    yield
      assert(result.text.contains("skipped\n       no   event.fee == 0.10"), result)
      assert(result.text.contains("matched\n       yes  event.fee < 0.10"), result)
      val input  = text.replace("units: Units", "units:Units") + "// Keep these  words.\n"
      val output = Format(input).fold(errors => fail(errors.mkString(", ")), identity)
      assert(output.endsWith("// Keep these  words."))
      assert(output.contains("units: Units"))
      assert(Format("edition").isLeft)

  test("check unsaved text against libraries on disk without changing the saved file"):
    val path = "examples/checkout/Sale.vow"
    Samples.read(path).flatMap: text =>
      IO.blocking:
        val changed = Workspace.open(path, Some(text.replace("order: Order", "order: Unknown")))
        assert(changed.resolved.left.exists(_.ascii.contains("V104")))
        assertEquals(Files.readString(Path.of(path)), text)
        assert(Workspace.open(path, Some(text)).checked(1000).isRight)

  test("format checking reports drift without writing the file"):
    Samples.scratch.use: dir =>
      val path = dir.resolve("file.vow")
      for
        _        <- IO.blocking(Files.writeString(path, "Desk.Open(n=1)\n"))
        checked  <- Main.execute(List("fmt", path.toString, "--check"))
        shown    <- Main.execute(List("fmt", path.toString))
        original <- Samples.read(path.toString)
        _        <- IO.blocking(Files.writeString(path, shown.text + "\n"))
        clean    <- Main.execute(List("fmt", path.toString, "--check"))
      yield
        assertEquals(checked.status, 1)
        assertEquals(original, "Desk.Open(n=1)\n")
        assertEquals(shown.text, "Desk.Open(n = 1)")
        assertEquals(clean.status, 0)
