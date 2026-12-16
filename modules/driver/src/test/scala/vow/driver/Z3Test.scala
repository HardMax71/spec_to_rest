package vow.driver

import cats.effect.IO
import munit.CatsEffectSuite
import smtlib.theories.Core
import smtlib.trees.CommandsResponses.GetValueResponseSuccess
import smtlib.trees.Terms.SNumeral
import smtlib.trees.Terms.Term
import vow.ScalaChecks
import vow.Verify

class Z3Test extends CatsEffectSuite:
  private def counter(rule: String): String =
    s"""edition 1 module Counter version 1
       |key Job
       |type Count = Int[0..2147483647]
       |source Desk = Start(n: Count)
       |process Counter by Job {
       |  state Result(n: Count)
       |  start Desk.Start(n) $rule
       |  otherwise reject No
       |}""".stripMargin

  private val original = counter("-> Result(n = n * 1)")

  private def check(rule: String): IO[Either[Response, Workspace.Verified]] =
    Workspace.verify(Driver.Input("counter.vow", counter(rule)), Verify.DefaultBudget).value

  test("a full Int range yields one verified calculation and a small executable test suite"):
    check("-> Result(n = n * 1)").map: answer =>
      val verified = answer.fold(error => fail(error.text), identity).checked
      assert(verified.proved)
      assertEquals(verified.examined, 1)
      val suite = ScalaChecks.emit(verified, 4).fold(errors => fail(errors.toString), identity)
      assert(suite.source.contains("2 decision"))

  test("one guard over 32 independent choices needs just two witnesses"):
    val fields      = (1 to 32).map(index => s"answer$index")
    val declaration = fields.map(name => s"$name: Answer").mkString(", ")
    val arguments   = fields.mkString(", ")
    val guard       = fields.map(name => s"$name == Yes").mkString(" and ")
    val source =
      s"""edition 1 module Checklist version 1
         |key Id
         |type Answer = Yes | No
         |source Desk = Open | Submit($declaration)
         |process Check by Id {
         |  state Waiting | Accepted
         |  start Desk.Open -> Waiting
         |  in Waiting {
         |    on Desk.Submit($arguments) when $guard -> Accepted else -> reject Missing
         |  }
         |  otherwise reject No
         |}""".stripMargin
    Workspace.verify(Driver.Input("checklist.vow", source), 3).value.map: result =>
      val checked = result.fold(error => fail(error.text), _.checked)
      assert(checked.proved)
      assertEquals(checked.examined, 3)
      val rule = checked.plan.rules.find(_.tests.nonEmpty).getOrElse(fail("Missing guard"))
      assertEquals(checked.solved.keySet, Set(rule.route))
      assertEquals(
        checked.solved(rule.route).map(_.matches(rule)).toSet,
        Set(true, false)
      )

  test("invalid, missing or contradictory solver values cannot cover a region"):
    IO:
      val plan       = Samples.plan(original).fold(errors => fail(errors.toString), identity)
      val route      = plan.activeRoutes.head
      val query      = new SmtQuery.Query(plan, route, vow.Symbolic.Purpose.Check)
      val problem    = query.compile.getOrElse(fail("Could not encode the counter"))
      val projection = problem.projection.getOrElse(fail("Missing witness projection"))
      val variable   = projection.term
      val bound      = projection.terms.head
      def witness(value: BigInt, result: Boolean): List[(Term, Term)] =
        List(variable -> SNumeral(value), bound -> Core.BoolConst(result))
      val valid = witness(Int.MaxValue, true)
      assert(problem.witness(GetValueResponseSuccess(valid)).isDefined)
      List(
        witness(BigInt(Int.MaxValue) + 1, true),
        witness(2, false),
        valid.reverse,
        valid.drop(1),
        valid ++ valid
      ).foreach: malformed =>
        assertEquals(problem.witness(GetValueResponseSuccess(malformed)), None)

  private def additional(rules: String): String =
    s"-> Result(n = n * 1)\n in Result(n) { $rules }"

  List(
    ("-> Result(n = n + 1)", "V211"),
    ("-> Result(n = n * n)", "V211"),
    (additional("on Desk.Start(n as x) when x > 2147483647 -> Result(n = x)"), "V205"),
    (
      additional("""on Desk.Start(n as x) when x > 1 -> Result(n = x - 1)
                  |on Desk.Start(n as x) when x == 2147483647 -> reject Max""".stripMargin),
      "V203"
    ),
    (
      additional("""on Desk.Start(n as another) -> Result(n = another)
                  |expect Desk.Start(n as other) -> Result(n)""".stripMargin),
      "V204"
    )
  ).foreach: (rule, code) =>
    test(s"replay symbolic counterexample $code for $rule"):
      check(rule).map: answer =>
        val error = answer.swap.getOrElse(fail("Incorrectly verified"))
        assertEquals(error.status, 1, error.text)
        assert(error.text.contains(code), error.text)
        if rule == "-> Result(n = n + 1)" then assert(error.text.contains("2147483647"), error.text)

  List(
    "examples/packing/v2.vow",
    "examples/appointments/Visit.vow",
    "modules/driver/src/test/resources/classify.vow",
    "modules/driver/src/test/resources/commitments.vow"
  ).foreach: file =>
    test(s"Z3 and exhaustive checking agree on every observable result of $file"):
      Samples.read(file).flatMap: source =>
        val plan   = Samples.plan(source).fold(errors => fail(errors.toString), identity)
        val routes = plan.activeRoutes.filter(_.fields.nonEmpty).toList
        Z3.coverRoutes(plan, routes, Verify.DefaultBudget, vow.Symbolic.Purpose.Check).map:
          result =>
            val coverage   = result.fold(error => fail(error.toString), identity)
            val exhaustive = Verify(plan).fold(errors => fail(errors.toString), identity)
            val symbolic = Verify.check(plan, Verify.DefaultBudget, coverage)
              .fold(errors => fail(errors.toString), identity)
            assertEquals(symbolic.proved, exhaustive.proved)
            assert(symbolic.examined <= exhaustive.examined)
            coverage.foreach: (route, witnesses) =>
              val probes = vow.Symbolic.observe(plan, route)
              def signature(cell: vow.Cell): List[Boolean] =
                probes.guards.map(_.matches(cell.values)) ++ probes.tests.map(
                  _.matches(cell.values)
                ) ++ probes.calculations.map: calc =>
                  calc.read(cell.values) match
                    case vow.Scalar.Number(_) => true
                    case _                    => false
              val space = new vow.Examples.Space(
                route,
                plan.schema,
                vow.Examples.pivots(plan),
                vow.Examples.calculated(plan)
              )
              assertEquals(witnesses.map(signature).toSet, space.cells.map(signature).toSet)

  private def verified(text: String): IO[Verify.Checked] =
    Workspace.verify(Driver.Input("counter.vow", text), Verify.DefaultBudget)
      .value.map(_.fold(error => fail(error.text), _.checked))

  test("equivalence needs a joint partition even when each decision has just one region"):
    val changed = original.replace("version 1", "version 2").replace("n * 1", "n * 0")
    for
      old    <- verified(original)
      next   <- verified(changed)
      result <- Z3.compare(old, next, Verify.DefaultBudget).value
    yield
      val report = result.fold(error => fail(error.toString), identity)
      assertEquals(old.examined, 1)
      assertEquals(next.examined, 1)
      assertEquals(report.cases, 2)
      assert(report.changes.nonEmpty)

  List(("n * 1", false), ("n * 0", true)).foreach: (expression, broken) =>
    test(s"verify a calculated migration field and emit tests for $expression"):
      val updated = original.replace("version 1", "version 2")
        .replace("Result(n: Count)", "Saved(n: Count, backup: Count)")
        .replace("Result(n = n * 1)", s"Saved(n, backup = $expression)")
      val mapping = """edition 1 module Counter version 1 -> 2 process Counter {
                      |  state Result(n) -> Saved(n, backup = n * 1)
                      |}""".stripMargin
      for
        old  <- verified(original)
        next <- verified(updated)
        spec  = vow.syntax.Parser.migration(mapping).fold(errors => fail(errors.toString), identity)
        resolved =
          vow.Migration.resolve(old, next, spec).fold(errors => fail(errors.toString), identity)
        result <- Z3.migrate(resolved, spec.module, Verify.DefaultBudget).value
      yield
        val checked = result.fold(errors => fail(errors.toString), identity)
        assertEquals(checked.report.broken, broken)
        val generated = checked.generate(40).fold(error => fail(error.toString), identity)
        assertEquals(generated.nonEmpty, !broken)

  test("a solver must exhaust every region within the budget"):
    val guarded = counter(additional("on Desk.Start(n as x) when x < n -> Result(n = x)"))
    Workspace.verify(Driver.Input("counter.vow", guarded), 2).value.map: result =>
      val error = result.swap.getOrElse(fail("unchecked region"))
      assertEquals(error.status, 3)
      assert(error.text.contains("V202"), error.text)
  test("a successful numeric check cannot publish an unsupported symbolic proof"):
    val rule = additional("""on Desk.Start(n as x) -> Result(n = x * 1)
                           |expect Desk.Start(n as x) -> Result(n = x)""".stripMargin)
    Samples.scratch.use: directory =>
      val path = directory.resolve("check.vow")
      val out  = directory.resolve("generated")
      for
        _       <- IO.blocking(java.nio.file.Files.writeString(path, counter(rule)))
        pass    <- Main.execute(List("check", path.toString))
        proof   <- Main.execute(List("build", path.toString, "--proof", "--out", out.toString))
        written <- IO.blocking(java.nio.file.Files.exists(out))
      yield
        assertEquals(pass.status, 0, pass.text)
        assertEquals(proof.status, 3, proof.text)
        assert(proof.text.contains("V215"), proof.text)
        assert(!written)
