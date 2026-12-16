package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite

import java.nio.file.Files

class FlowCompareTest extends CatsEffectSuite:
  private val base    = "examples/checkout/shop.vow"
  private val revised = "examples/checkout/record.vow"

  List((base, revised), (revised, base)).foreach: (a, b) =>
    test(s"preserve both receipt orders from $a to $b"):
      Main.execute(List("diff", a, b)).map: result =>
        assertEquals(result.status, 0)
        assertEquals(
          result.text,
          "PASS  Checkout\n\nThe two flows give the same observable results.\nCompared 5 reachable pairs of states across 3 inputs.\nChecked all listed inputs."
        )

  test("two independently scheduled instances share one resource"):
    Main.execute(List("explore", "examples/studio/batch.vow")).map: result =>
      assertEquals(result.status, 0, result)
      assert(
        result.text.contains("7 reachable states and 5 inputs") && result.text.contains(
          "within 4 accepted external events"
        ) && result.text.contains("Checked all listed inputs."),
        result
      )

  test("a prefix of the reachable pairs cannot establish agreement"):
    Main.execute(List("diff", base, revised, "--budget", "6")).map: result =>
      assertEquals(result.status, 3, result)
      assert(result.text.startsWith("INCONCLUSIVE V202"), result)

  test("flow comparisons have no migration parameter"):
    Main.execute(List("diff", base, revised, "--migration", "x")).map(_.status).assertEquals(2)

  private lazy val steps = """edition 1 module Session version 1
    |key Job
    |source Desk = Start(job: Job) | Repeat | Close
    |sink Work = Release(job: Job)
    |process Task by Job {
    |  state Open(job: Job) | Final
    |  start Desk.Start(job) -> Open(job)
    |  in Open(job) {
    |    on Desk.Repeat -> Open(job)
    |    on Desk.Close -> Final emit Work.Release(job)
    |  }
    |  otherwise reject Inapplicable
    |}""".stripMargin
  private lazy val offers = """edition 1 flow Service {
    |  use Task finish Final
    |  offer Task.Desk.Start(job=@Blue)
    |  offer Task.Desk.Start(job=@Pink)
    |  offer Task.Desk.Repeat
    |  offer Task.Desk.Close
    |}""".stripMargin

  private def check(
      source: String,
      flow: String,
      old: String = steps,
      original: String = offers,
      flags: List[String] = Nil
  ): IO[Response] =
    Samples.scratch.use: dir =>
      def put(name: String, process: String, spec: String): IO[String] =
        IO.blocking:
          val folder = Files.createDirectory(dir.resolve(name))
          val _      = Files.writeString(folder.resolve("Task.vow"), process)
          Files.writeString(folder.resolve("spec.vow"), spec).toString
      for
        a      <- put("a", old, original)
        b      <- put("b", source, flow)
        result <- Main.execute(List("diff", a, b) ++ flags)
      yield result

  test("open comparisons remember arguments from both versions across steps"):
    val model = steps.replace(" | Repeat", " | Repeat(other: Job)")
      .replace("Desk.Repeat ->", "Desk.Repeat(other) ->")
    val inputs = """edition 1 flow Service {
      | use Task finish Final
      | accept Task.Desk.Start accept Task.Desk.Repeat
      | offer Task.Desk.Close
      |}""".stripMargin
    val all = List("--all-inputs")
    for
      same <- check(model, inputs, model, inputs, all)
      changed <- check(
                   model.replace(
                     "-> Open(job)\n    on Desk.Close",
                     "-> Open(job = other)\n    on Desk.Close"
                   ),
                   inputs,
                   model,
                   inputs,
                   all
                 )
      narrowed <-
        check(
          model,
          inputs.replace("accept Task.Desk.Repeat", "offer Task.Desk.Repeat(other=@Fresh0)"),
          model,
          inputs,
          all
        )
    yield
      assertEquals(same.status, 0, same)
      assert(same.text.contains("7 inputs"), same)
      assertEquals(changed.status, 1, changed)
      assert(changed.text.contains("Release(job=\"sample-2\")"), changed)
      assertEquals(narrowed.status, 1, narrowed)
      assert(narrowed.text.contains("Open inputs changed"), narrowed)

  List(
    ("internal state rename", steps.replace("Open", "Active"), offers, 0, "4 reachable pairs"),
    (
      "offer order",
      steps,
      offers.replace("Blue", "X").replace("Pink", "Blue").replace("@X", "@Pink"),
      0,
      "PASS  Service"
    ),
    (
      "open inputs",
      steps,
      offers.replace("finish Final", "finish Final accept Task.Desk.Start"),
      3,
      "V408"
    ),
    (
      "different offer",
      steps,
      offers.replace("Pink", "Red"),
      1,
      "Removed: Task.Desk.Start(job=@Pink)"
    ),
    (
      "removed request",
      steps.replace(" emit Work.Release(job)", ""),
      offers,
      1,
      "1. Task.Desk.Start(job=@Blue)\n  2. Task.Desk.Close"
    ),
    (
      "new rejection",
      steps.replace("Repeat -> Open(job)", "Repeat -> reject Again"),
      offers,
      1,
      "Again"
    ),
    ("different request name", steps.replace("Release", "Deliver"), offers, 1, "Public contract"),
    ("change finish", steps, offers.replace("finish Final", "finish Open"), 1, "Finished"),
    (
      "forbidden state",
      steps,
      offers.replace("finish Final", "finish Final avoid Task.Final"),
      1,
      "V404"
    ),
    ("renamed flow", steps, offers.replace("Service", "Review"), 1, "Flow name changed")
  ).foreach: (label, process, flow, status, message) =>
    test(label):
      check(process, flow).map: response =>
        assertEquals(response.status, status, response)
        assert(response.text.contains(message), response)

  List(
    (
      "Cargo.Batch",
      "Queued | Stopped",
      " and group == target",
      "Reviewer.Approve(batch=@M, group=@Other",
      List(
        "Report.Frozen(batch=@M,group=@Local)",
        "Reviewer.Approve(group=@Other,batch=@M)",
        "Reviewer.Decline"
      )
    ),
    (
      "Cargo.Delivery",
      "Filed",
      " emit Files.Locate(file)",
      "Store.NoReply",
      List(
        "Partner.Proof(file=@Waybill)",
        "Store.NoReply",
        "Clerk.Located(file=@Waybill,receipt=@R)"
      )
    ),
    (
      "Office.Estimate",
      "Held | ComparisonRequested",
      " and draft == approved",
      "Desk.Approve",
      List(
        "Desk.Start(line=@Design,revision=1)",
        "Analyst.Prepared(line=@Design,revision=1,draft=@Current)",
        "Desk.Approve(revision=1,draft=@Earlier)",
        "Analyst.Incomplete"
      )
    ),
    (
      "Office.Document",
      "Complete | Partial",
      " emit Staff.Investigate(file, draft)",
      "Drive.Uncertain",
      List(
        "Editor.Begin(draft=@Copy)",
        "Drive.Created(file=@F)",
        "Drive.Uncertain(file=@F)"
      )
    ),
    (
      "Office.Disconnect",
      "Disconnected",
      " emit Action.Inspect(generation)",
      "Service.Uncertain",
      List(
        "Account.Active(generation=@A)",
        "Account.Remove",
        "Service.Uncertain",
        "Service.Gone(generation=@A)"
      )
    )
  ).foreach: (module, end, removed, event, inputs) =>
    test(s"find changed behavior in $module"):
      Samples.corpus.flatMap: corpus =>
        val prior  = corpus.find(_.contains(s"module $module version")).getOrElse(fail(module))
        val events = inputs.map("offer Task." + _).mkString(" ")
        val spec   = s"edition 1 flow Test { use Task finish $end $events }"
        check(prior.replace(removed, ""), spec, prior, spec).map: report =>
          assertEquals(report.status, 1, report)
          assert(report.text.contains("V409 Flow behavior changed."), report)
          assert(report.text.contains(event), report)
