package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite

import java.nio.file.Files

class InputDomainTest extends CatsEffectSuite:
  private val payment  = "examples/checkout/payments.vow"
  private val batch    = "examples/studio/batch.vow"
  private val typed    = "--all-inputs"
  private val anyCases = "--any-cases"

  List(
    (List("explore", payment), 0, "Only the supplied examples were checked."),
    (List("explore", payment, anyCases), 3, "V408"),
    (
      List("explore", payment, anyCases, typed),
      0,
      "each case finishes within 2 accepted external events"
    ),
    (List("explore", payment, typed, "--proof"), 0, "input_scope = ''all typed inputs''"),
    (
      List("verify", payment, "AF(finished)", typed),
      0,
      "7 reachable states and 6 inputs for 1 case.\nCovered every allowed input"
    ),
    (List("verify", payment, "AG(not deadlock)", typed, "--cases", "2"), 0, "49 reachable states"),
    (List("verify", payment, "AF(finished)", typed, "--proof"), 0, "theory Vow_Temporal"),
    (List("explore", batch, anyCases, "--proof"), 0, "pool_completion"),
    (List("explore", batch, anyCases, "--cases", "1"), 2, "Unexpected option"),
    (List("explore", batch, "--cases", "1", anyCases), 2, "Unexpected option"),
    (List("diff", payment, payment, typed), 0, "Covered every allowed input"),
    (List("diff", Samples.first, Samples.second, typed), 2, "two flows")
  ).foreach: (args, status, expected) =>
    test(args.mkString(" ")):
      Main.execute(args).map: actual =>
        assertEquals(actual.status, status, actual)
        assert(actual.text.contains(expected), actual)

  private def check(
      source: String,
      body: String,
      flags: String*
  )(inspect: Response => Unit): IO[Unit] =
    Samples.scratch.use: dir =>
      val path = dir.resolve("sample.vow")
      IO.blocking:
        val _ = Files.writeString(dir.resolve("One.vow"), source)
        val _ = Files.writeString(path, s"edition 1 flow Demo { use One finish Closed $body }")
      *> Main.execute(List("explore", path.toString, typed) ++ flags).map(inspect)

  private def pair(kind: String, op: String): String =
    s"""edition 1 module One version 1
       |key Job
       |$kind
       |source Desk = Start(value: Item) | End(input: Item)
       |process Job by Job {
       |  state Saved(value: Item) | Closed | Wrong
       |  start Desk.Start(value) -> Saved(value)
       |  in Saved(value) {
       |    on Desk.End(input) when input $op value -> Closed else -> Wrong
       |  }
       |  otherwise reject No
       |}""".stripMargin

  private def all(value: String): String =
    s"""avoid One.Wrong
       |accept One.Desk.Start accept One.Desk.End
       |offer One.Desk.Start(value=$value) offer One.Desk.End(input=$value)""".stripMargin

  List(
    ("key Item", "==", "\"sample-1\"", 1, "input=\"sample-2\""),
    ("instant Item", "==", "999ms", 1, "input=0ms"),
    ("instant Item", "<=", "1ms", 1, "input=2ms"),
    ("type Item = Int[1..2147483647]", "==", "1", 1, "input=2"),
    ("type Item = Int[1..2147483647]", "<=", "1", 3, "4294967294 representative events"),
    ("type Item = decimal[0.00..0.02]", "<=", "0.00", 1, "input=0.01"),
    ("type Item = sequence[Wrap | Print, 2]", "==", "[]", 1, "input=[Print]"),
    ("type Item = optional[Gift | Return]", "==", "[]", 1, "input=[Gift]")
  ).foreach: (kind, op, literal, status, expected) =>
    test(s"preserve $kind $op including pinned values"):
      check(pair(kind, op), all(literal), "--proof"): report =>
        assertEquals(report.status, status, report)
        assert(report.text.contains(expected), report)
        assert(!report.text.contains("theory "))

  test("an accept-only flow needs no artificial example and an empty interface is invalid"):
    val model = pair("key Item", "==")
    for
      _ <- check(model, "accept One.Desk.Start accept One.Desk.End"): actual =>
             assertEquals(actual.status, 1, actual)
             assert(actual.text.contains("ERROR V406  Demo is stuck."), actual)
             assert(actual.text.contains("One  Wrong"), actual)
      _ <- check(model, ""): actual =>
             assertEquals(actual.status, 1, actual)
             assert(actual.text.contains("sample.vow:1:"), actual)
    yield ()

  test("cutoffs between literals do not omit a gap or invent numeric neighbors"):
    val model =
      pair("type Item = Int[1..2147483647]", "==").replace("input == value", "input <= 1000000000")
    check(model, all("1")): actual =>
      assertEquals(actual.status, 1, actual)
      assert(actual.text.contains("input=1000000001"), actual)
