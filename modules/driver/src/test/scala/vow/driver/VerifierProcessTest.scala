package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import vow.Tla
import vow.Verify
import vow.isabelle.DecisionCore as Compiler

import java.nio.file.Files
import java.util.concurrent.LinkedBlockingQueue
import scala.concurrent.duration.DurationInt

class VerifierProcessTest extends CatsEffectSuite:
  test("the temporal checker rejects circular ranks and unjustified negative answers"):
    IO:
      val retry = Some(BigInt(1))
      val goal  = Some(BigInt(0))
      assert(!Compiler.rank_ok(true, true, false, retry, List(retry)))
      assert(!Compiler.rank_ok(false, true, false, None, List(goal, None)))
      assert(!Compiler.rank_ok(true, true, false, retry, List(goal, None)))
      assert(!Compiler.rank_ok(false, true, false, retry, Nil))
      assert(Compiler.rank_ok(false, true, false, retry, List(goal, None)))
      assert(Compiler.rank_ok(true, true, false, None, List(goal, None)))
      assert(Compiler.rank_ok(true, false, true, goal, Nil))

  test("cancelling verification stops the solver and waits for the blocked reader"):
    val ready     = new LinkedBlockingQueue[Process]()
    val completed = new LinkedBlockingQueue[Int]()
    val command   = new ProcessBuilder("z3", "-in", "-smt2")
    val run = VerifierProcess.run(command, 30.seconds): process =>
      ready.put(process)
      completed.put(process.getInputStream.read())
    for
      task   <- run.start
      solver <- IO.interruptible(ready.take()).timeout(10.seconds)
      _      <- task.cancel.timeout(10.seconds)
    yield
      assert(!solver.isAlive)
      assertEquals(completed.size(), 1)

  test("concurrent TLC checks validate completion and detect an invalid initial state"):
    val path = "examples/checkout/shop.vow"
    IO.both(
      FlowFile.verify(path, "AF(finished)", Verify.DefaultBudget, 1, false, false),
      FlowFile.verify(path, "AG(finished)", Verify.DefaultBudget, 1, false, false)
    ).map: (pass, fail) =>
      assertEquals(pass.status, 0, pass.text)
      assertEquals(fail.status, 1, fail.text)
      List(pass, fail).foreach(result =>
        assert(result.text.contains("TLC confirmed this result."), result)
      )

  test("TLC composes a large pool and enforces a shared slot even on the first step"):
    Samples.scratch.use: directory =>
      val module = """edition 1 module Job version 1
                     |key Job
                     |source Desk = Start | End
                     |process Job by Job {
                     |  state Ready | Done
                     |  start Desk.Start -> Ready
                     |  in Ready { on Desk.End -> Done }
                     |  otherwise reject No
                     |}""".stripMargin
      // Only Start is offered. The first job consumes the only slot forever.
      val flow = """edition 1 flow Work {
                   |  use Job finish Done
                   |  capacity Seat 1 when Job.Ready
                   |  offer Job.Desk.Start
                   |}""".stripMargin
      val path = directory.resolve("work.vow")
      def query(property: String): IO[Response] =
        Main.execute(List("verify", path.toString, property, "--cases", "20"))
      for
        _     <- IO.blocking(Files.writeString(directory.resolve("Job.vow"), module))
        _     <- IO.blocking(Files.writeString(path, flow))
        stuck <- query("AX(deadlock)")
        done  <- query("EF(finished)")
      yield
        assertEquals(stuck.status, 0, stuck.text)
        assertEquals(done.status, 1, done.text)
        assert(stuck.text.contains("TLC checked 20 cases."), stuck.text)

  List(
    (0, Set.empty[Int]),
    (0, Set(2193)),
    (0, Set(2193, 2186, 2116)),
    (12, Set(2116, 2186)),
    (13, Set(2110, 2186)),
    (13, Set(2116, 2186, 2193)),
    (255, Set(2186))
  ).foreach: (exit, codes) =>
    test(s"no verdict from incomplete or inconsistent TLC results $exit $codes"):
      IO:
        val model = Tla.Model("", every = true, negated = true, states = 1)
        assert(Tlc.verdict(model, exit, codes).isLeft)
