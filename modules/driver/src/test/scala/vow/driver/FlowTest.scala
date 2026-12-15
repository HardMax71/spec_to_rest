package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Verify

import java.nio.file.Files

class FlowTest extends CatsEffectSuite:
  private val checkout = "examples/checkout/shop.flow"
  private val worker = """edition 1 module One version 1
    |key Job
    |source Desk = Start | Done | Wait
    |process Job by Job {
    |  state Open | Closed | Unused
    |  start Desk.Start -> Open
    |  in Open {
    |    on Desk.Done -> Closed
    |    on Desk.Wait -> Open
    |  }
    |  otherwise reject No
    |}""".stripMargin

  private def inspect(
      body: String,
      model: String = worker,
      limit: Int = Verify.DefaultBudget,
      proof: Boolean = false
  ): IO[Response] =
    Samples.scratch.use: dir =>
      val source = dir.resolve("sample.flow")
      IO.blocking:
        val _ = Files.writeString(dir.resolve("One.vow"), model)
        val _ = Files.writeString(source, s"edition 1 flow Test { use One finish Closed $body }")
      *> FlowFile.explore(source.toString, limit, proof)

  test("explore both interleavings of stock and payment receipts"):
    Main.execute(List("explore", checkout)).map: result =>
      assertEquals(result.status, 0)
      assert(
        result.text.contains("5 configurations | 3 offers | closed inputs | at most 3"),
        result
      )

  List(
    ("offer One.Desk.Start", 1, "V406 DEADLOCK"),
    ("offer One.Desk.Start offer One.Desk.Wait offer One.Desk.Done", 1, "Repeat: One.Desk.Wait"),
    ("offer One.Desk.Start offer One.Desk.Done", 0, "UNREACHABLE under offers | One.Unused"),
    ("accept One.Desk.Wait offer One.Desk.Start offer One.Desk.Done", 0, "SAMPLES ONLY"),
    ("avoid One.Open offer One.Desk.Start", 1, "V404 Forbidden state One.Open"),
    ("avoid One.Missing offer One.Desk.Start", 1, "Unknown state One.Missing"),
    ("offer Other.Desk.Start", 1, "Unknown participant"),
    ("offer One.Desk.Missing", 1, "Unknown source event"),
    ("link One.Desk.Start -> One.Desk.Wait offer One.Desk.Start", 1, "Unknown sink"),
    ("use Other finish Done offer One.Desk.Start", 1, "Expected a local file Other.vow"),
    ("use One finish Closed offer One.Desk.Start", 1, "Duplicate name")
  ).foreach: (body, status, expected) =>
    test(body):
      inspect(body).map: response =>
        assertEquals(response.status, status, response)
        assert(response.text.contains(expected), response)

  test("export the reachable graph with a concrete bound and digest"):
    Main.execute(List("explore", checkout, "--proof")).map: result =>
      assertEquals(result.status, 0)
      assert(result.text.startsWith("theory Vow_Certificate"))
      assert(result.text.contains("(3, False, [1])"))
      assert(result.text.contains("(2, False, [2, 3])"))
      assert(result.text.contains("(0, True, [])"))
      assert(result.text.contains(raw"n \<le> 3"))
      assert(result.text.matches("(?s).*flow_sha256 = ''[a-f0-9]{64}''.*"))

  test("refuse a certificate for open inputs"):
    inspect("accept One.Desk.Wait offer One.Desk.Start offer One.Desk.Done", proof = true).map:
      result =>
        assertEquals(result.status, 3)
        assert(result.text.startsWith("V408"))

  private lazy val sending = worker.replace("process Job", "sink Next = Try\nprocess Job")
    .replace("start Desk.Start -> Open", "start Desk.Start -> Open emit Next.Try")

  List(
    ("One.Desk.Wait", "offer One.Desk.Wait", "cannot also arrive"),
    ("One.Desk.Start", "", "V401"),
    ("One.Desk.Done", "", "TERMINATES")
  ).foreach: (input, extra, result) =>
    test(s"wire $input"):
      inspect(s"link One.Next.Try -> $input offer One.Desk.Start $extra", sending).map: response =>
        assert(response.text.contains(result), response)

  test("a rejected link aborts the whole delivery"):
    val model = sending.replace("on Desk.Wait -> Open", "on Desk.Wait -> reject NotReady")
    inspect("link One.Next.Try -> One.Desk.Wait offer One.Desk.Start", model).map: response =>
      assertEquals(response.status, 1)
      assert(response.text.contains("V405 One.Desk.Wait rejected: NotReady"), response)

  test("internal cycles stop with an inconclusive answer"):
    val model = sending.replace("on Desk.Wait -> Open", "on Desk.Wait -> Open emit Next.Try")
    inspect("link One.Next.Try -> One.Desk.Wait offer One.Desk.Start", model, 20).map: response =>
      assertEquals(response.status, 3)
      assert(response.text.contains("V403"), response)

  test("do not prove a sampled prefix when exploration exceeds its budget"):
    inspect("offer One.Desk.Start offer One.Desk.Done offer One.Desk.Wait", limit = 4).map:
      response =>
        assertEquals(response.status, 3)
        assert(!response.text.contains("TERMINATES"))

  test("distinct local types cannot cross a link on spelling alone"):
    Samples.scratch.use: dir =>
      val source = dir.resolve("distinct.flow")
      val model = sending.replace("Next = Try", "Next = Try(job: Job)")
        .replace("Desk = Start", "Desk = Start(job: Job)").replace(
          "Desk.Start ->",
          "Desk.Start(job) ->"
        )
        .replace("emit Next.Try", "emit Next.Try(job)")
      IO.blocking:
        val _ = Files.writeString(dir.resolve("One.vow"), model)
        val _ = Files.writeString(dir.resolve("Two.vow"), model.replace("module One", "module Two"))
        val _ = Files.writeString(
          source,
          "edition 1 flow TwoJobs { use One finish Closed use Two finish Closed link One.Next.Try -> Two.Desk.Start offer One.Desk.Start(job=@X) }"
        )
      *> FlowFile.explore(source.toString, 100).map: response =>
        assert(response.text.contains("pinned library"), response)
