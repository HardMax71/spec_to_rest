package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.driver.CaseLog.Command

class LeaseTest extends CatsEffectSuite:
  private val checkout = "examples/checkout/shop.vow"
  private val open     = Command.Post("sale", 0, "Sale.Desk.Submit(order=@Blue)")
  private val id       = "sale.1"

  private def claimed(body: CaseLog => Unit): IO[Unit] =
    FlowFile.open(checkout, 1000).map: opened =>
      val log =
        for
          file     <- opened
          empty    <- CaseLog.restore(file, None, 1000)
          started  <- empty.perform(open, 80)
          reserved <- started.log.perform(Command.Claim(id, 50), 100)
          reloaded <- CaseLog.restore(file, Some(reserved.log.serialize), 1000)
        yield reloaded
      body(log.fold(e => fail(e.text), identity))

  List(
    (Command.Claim(id, 70), 149L),
    (Command.Claim(id, 0), 150L),
    (Command.Claim(id, Long.MaxValue), 150L),
    (Command.Ack(id, None), 101L),
    (Command.Ack(id, Some(2)), 150L),
    (Command.Ack(id, Some(2)), 99L),
    (Command.Ack(id, Some(3)), 149L),
    (Command.Defer(id, 500, None), 101L),
    (Command.Defer(id, 500, Some(2)), 150L)
  ).foreach: (command, now) =>
    test(s"reject $command at $now"):
      claimed(log => assert(log.perform(command, now).isLeft))

  test("reissue at expiry, fence the prior worker and preserve a retry time"):
    claimed: log =>
      def current(book: CaseLog, cmd: Command, now: Long): CaseLog =
        book.perform(cmd, now).fold(e => fail(e.text), _.log)
      assert(log.perform(Command.Pending(true), 149).exists(!_.result.contains(id)))
      assert(log.perform(Command.Pending(true), 150).exists(_.result.contains(id)))
      val second = current(log, Command.Claim(id, 50), 150)
      assert(second.perform(Command.Ack(id, Some(2)), 151).isLeft)
      val retry = current(second, Command.Defer(id, 300, Some(3)), 160)
      assert(retry.perform(Command.Claim(id, 100), 299).isLeft)
      assert(retry.perform(Command.Ack(id, None), 300).isLeft)
      val third = current(retry, Command.Claim(id, 50), 300)
      val done  = current(third, Command.Ack(id, Some(5)), 349)
      assertEquals(done.revision, 1L)
      assertEquals(done.requests.map(_.id), Vector("sale.2"))
      assert(CaseLog.restore(done.file, Some(done.serialize), done.budget).exists(
        _.serialize == done.serialize
      ))

  test("the CLI retains a live claim across an upgrade"):
    Samples.scratch.use: dir =>
      val original = dir.resolve("a").toString
      val target   = dir.resolve("b").toString
      val next     = "examples/checkout/record.vow"
      for
        _ <- Main.execute(List(
               "post",
               checkout,
               original,
               "--id",
               "sale",
               "--at",
               "0",
               "Sale.Desk.Submit(order=@Blue)"
             ))
        claim <- Main.execute(List("claim", checkout, original, id, "--for", "60000"))
        moved <- Main.execute(List("upgrade", checkout, next, original, "--out", target))
        wrong <- Main.execute(List("ack", next, target, id))
        ack   <- Main.execute(List("ack", next, target, id, "--token", "2"))
      yield
        assert(claim.text.contains("CLAIMED sale.1 token 2"), claim)
        assertEquals(moved.status, 0, moved)
        assertEquals(wrong.status, 1, wrong)
        assertEquals(ack.status, 0, ack)
