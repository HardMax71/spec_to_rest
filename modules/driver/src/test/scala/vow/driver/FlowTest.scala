package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Requirements
import vow.Verify

import java.nio.file.Files

class FlowTest extends CatsEffectSuite:
  private val checkout = "examples/checkout/shop.vow"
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
      val source = dir.resolve("sample.vow")
      IO.blocking:
        val _ = Files.writeString(dir.resolve("One.vow"), model)
        val _ = Files.writeString(source, s"edition 1 flow Test { use One finish Closed $body }")
      *> FlowFile.explore(source.toString, limit, proof)

  test("explore both interleavings of stock and payment receipts"):
    Main.execute(List("explore", checkout)).map: result =>
      assertEquals(result.status, 0)
      assert(
        result.text.contains("within 3 accepted external events") &&
          result.text.contains("5 reachable states and 3 inputs") && result.text.contains(
            "Checked all listed inputs."
          ),
        result
      )

  List(
    ("offer One.Desk.Start", 1, "ERROR V406  Test is stuck."),
    (
      "offer One.Desk.Start offer One.Desk.Wait offer One.Desk.Done",
      1,
      "Repeat these events\n  1. One.Desk.Wait"
    ),
    (
      "offer One.Desk.Start offer One.Desk.Done",
      0,
      "States never reached with these inputs\n  One.Unused"
    ),
    ("accept One.Desk.Wait offer One.Desk.Start offer One.Desk.Done", 0, "LIMITED  Test"),
    ("avoid One.Open offer One.Desk.Start", 1, "ERROR V404  Test\n\nForbidden state One.Open"),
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
        assert(result.text.startsWith("INCONCLUSIVE V408"))

  private lazy val sending = worker.replace("process Job", "sink Next = Try\nprocess Job")
    .replace("start Desk.Start -> Open", "start Desk.Start -> Open emit Next.Try")

  List(
    ("One.Desk.Wait", "offer One.Desk.Wait", "cannot also arrive"),
    ("One.Desk.Start", "", "V401"),
    ("One.Desk.Done", "", "PASS  Test")
  ).foreach: (input, extra, result) =>
    test(s"wire $input"):
      inspect(s"link One.Next.Try -> $input offer One.Desk.Start $extra", sending).map: response =>
        assertEquals(response.status, if result == "PASS  Test" then 0 else 1, response)
        assert(response.text.contains(result), response)

  test("a rejected link aborts the whole delivery"):
    val model = sending.replace("on Desk.Wait -> Open", "on Desk.Wait -> reject NotReady")
    inspect("link One.Next.Try -> One.Desk.Wait offer One.Desk.Start", model).map: response =>
      assertEquals(response.status, 1)
      assert(
        response.text.contains("ERROR V405  Test\n\nOne.Desk.Wait rejected: NotReady"),
        response
      )

  test("internal cycles stop with an inconclusive answer"):
    val model = sending.replace("on Desk.Wait -> Open", "on Desk.Wait -> Open emit Next.Try")
    inspect("link One.Next.Try -> One.Desk.Wait offer One.Desk.Start", model, 20).map: response =>
      assertEquals(response.status, 3)
      assert(response.text.contains("V403"), response)

  test("do not prove a sampled prefix when exploration exceeds its budget"):
    inspect("offer One.Desk.Start offer One.Desk.Done offer One.Desk.Wait", limit = 4).map:
      response =>
        assertEquals(response.status, 3)
        assert(!response.text.contains("PASS  Test"))

  test("distinct local types cannot cross a link on spelling alone"):
    Samples.scratch.use: dir =>
      val source = dir.resolve("distinct.vow")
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

  List(
    ("offer One.Desk.Start", "V406"),
    (
      "accept One.Desk.Wait offer One.Desk.Start offer One.Desk.Done",
      "Repeat these events\n  1. One.Desk.Wait"
    )
  ).foreach: (ports, expected) =>
    test(s"check and build refuse $expected even outside the example offers"):
      Samples.scratch.use: directory =>
        val path = directory.resolve("work.vow")
        val code = directory.resolve("TestFlow.scala")
        for
          _ <- IO.blocking:
                 val _ = Files.writeString(directory.resolve("One.vow"), worker)
                 val _ = Files.writeString(
                   path,
                   s"// process Test\nedition 1 flow Test { use One finish Closed $ports }"
                 )
                 Files.writeString(code, "old")
          checked <- Main.execute(List("check", path.toString))
          result  <- Main.execute(List("build", path.toString, "--out", directory.toString))
          _       <- Samples.read(code.toString).assertEquals("old")
        yield
          assertEquals(checked, result)
          assertEquals(result.status, 1, result)
          assert(result.text.contains(expected), result)

  test("flow build never publishes an unresolved result"):
    Samples.scratch.use: directory =>
      Main.execute(List("build", instalments, "--budget", "32", "--out", directory.toString)).flatMap:
        result =>
          IO.blocking:
            assertEquals(result.status, 3, result)
            assert(result.text.contains("V403 Temporal analysis"), result)
            assertEquals(directory.toFile.list().toList, Nil)

  test("a protected participant keeps its behavior through formatting without losing provenance"):
    Samples.scratch.use: directory =>
      val payment = "examples/checkout/Payment.vow"
      val model   = directory.resolve("Payment.vow")
      val flow    = "examples/checkout/payments.vow"
      val path    = directory.resolve("flow.vow")
      for
        source <- Samples.read(payment)
        _ <- IO.blocking:
               val _ = Files.createDirectory(directory.resolve("Shop"))
               val _ = Files.copy(
                 java.nio.file.Path.of("examples/checkout/Shop/Types.v1.vow"),
                 directory.resolve("Shop/Types.v1.vow")
               )
               val _ = Files.copy(
                 java.nio.file.Path.of(payment + ".lock"),
                 directory.resolve("Payment.vow.lock")
               )
               val _ = Files.copy(java.nio.file.Path.of(flow), path)
               Files.writeString(
                 model,
                 "// flow is a comment\n" + source.replace("order: Order", "order : Order") + "\n"
               )
        original  <- Main.execute(List("inspect", flow))
        modified  <- Main.execute(List("inspect", path.toString))
        same      <- Main.execute(List("diff", flow, path.toString, "--all-inputs"))
        _         <- IO.blocking(Files.writeString(model, source.replace("NotApplicable", "Refused")))
        different <- Main.execute(List("diff", flow, path.toString, "--all-inputs"))
      yield
        assertEquals(same.status, 0, same)
        assertNotEquals(
          original.text.linesIterator.toList.last,
          modified.text.linesIterator.toList.last
        )
        assertEquals(different.status, 1, different)
        assert(different.text.contains("protected Payment"), different)

  private def rejectsChange(
      path: String,
      before: String,
      after: String,
      expected: String
  ): IO[Unit] =
    Samples.read(path).flatMap: source =>
      assert(source.contains(before), before)
      FlowFile.open(path, Verify.DefaultBudget, Some(source.replace(before, after))).map: result =>
        assert(result.left.exists(r => r.status == 1 && r.text.contains(expected)), result)

  private lazy val receiving = "examples/receiving/stock.vow"

  List(
    ("use Inbound journal", "use Inbound finish Received", "journal source"),
    ("use Inventory finish Posted", "use Inventory journal", "Expected a receipt journal"),
    ("accept Inventory.Dock.Release", "accept Inbound.Dock.Finish", "Unknown source"),
    ("link Inbound.Inventory.Release -> Inventory.Dock.Release", "", "Link every journal request"),
    (
      "accept Inventory.Dock.Release",
      "accept Inventory.Dock.Release offer Inbound.Dock.Finish",
      "Post through the journal"
    )
  ).foreach: (before, after, reason) =>
    test(s"journal composition rejects changes because $reason"):
      rejectsChange(receiving, before, after, reason)

  test("journal scope is visible in the verification result and host obligations"):
    for
      result <- Main.execute(List("check", receiving))
      host   <- Main.execute(List("inspect", receiving, "--requirements"))
    yield
      assertEquals(result.status, 0, result)
      assert(result.text.contains("after the application accepts journal entries"))
      assert(host.text.contains("Inbound journal Unload"))
      assert(host.text.contains("commit the accepted journal entry"))
      assert(!host.text.contains("Inbound.Inventory.Release"))

  test("upgrade reports removed journal duties together with a changed capacity"):
    val direct = """edition 1 flow Receiving {
      |  use One finish Closed
      |  capacity Bin 2 when One.Open
      |  accept One.Desk.Start
      |  accept One.Desk.Done
      |}""".stripMargin
    Samples.scratch.use: dir =>
      for
        _   <- IO.blocking(Files.writeString(dir.resolve("One.vow"), worker))
        old <- FlowFile.open(receiving, Verify.DefaultBudget)
        fresh <-
          FlowFile.open(dir.resolve("direct.vow").toString, Verify.DefaultBudget, Some(direct))
      yield
        val before = old.fold(e => fail(e.text), _.flow)
        val after  = fresh.fold(e => fail(e.text), _.flow)
        val delta  = Requirements.upgrade(before, after).getOrElse(fail("Expected host changes"))
        assert(delta.contains("Removed: Inbound journal Unload"), delta)
        assert(delta.contains("Added: capacity Bin 2"), delta)

  private lazy val instalments = "examples/checkout/instalments.vow"

  List(
    ("Terminal 2", "Terminal 3", "V413"),
    ("2 cases", "0 cases", "V412"),
    ("2 cases", "1 cases", "V412"),
    ("as Deposit, Balance", "as Deposit, Deposit", "Duplicate name"),
    ("check EF", "check XYZ", "V412")
  ).foreach: (before, after, code) =>
    test(s"declared obligations reject $after"):
      rejectsChange(instalments, before, after, code)

  test("emit individual proofs for every declared flow check"):
    Samples.scratch.use: folder =>
      for
        result <- Main.execute(List("build", instalments, "--proof", "--out", folder.toString))
        first  <- Samples.read(folder.resolve("Vow_Check_1.thy").toString)
        second <- Samples.read(folder.resolve("Vow_Check_2.thy").toString)
      yield
        assertEquals(result.status, 0, result)
        assert(first.startsWith("theory Vow_Check_1"))
        assert(second.startsWith("theory Vow_Check_2"))
        assert(second.contains("theorem holds"))
