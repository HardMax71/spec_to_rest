package vow.driver

import cats.data.EitherT
import cats.effect.IO
import smtlib.interpreters.ProcessInterpreter
import smtlib.trees.Commands
import smtlib.trees.CommandsResponses
import vow.Cell
import vow.Compare
import vow.Examples
import vow.Migration
import vow.Name
import vow.Plan
import vow.Problem
import vow.Route
import vow.Symbolic
import vow.Verify

import scala.annotation.tailrec
import scala.concurrent.duration.DurationInt

private[driver] object Z3:
  import vow.Examples.Coverage

  def cover(plan: Plan, budget: Int): IO[Either[Problem, Coverage]] =
    coverRoutes(
      plan,
      Examples.inputs(plan).routes,
      budget,
      Symbolic.Purpose.Check
    )

  def compare(
      previous: Verify.Checked,
      current: Verify.Checked,
      budget: Int
  ): EitherT[IO, Problem, Compare.Report] =
    for
      _     <- EitherT.fromEither[IO](Compare.compatible(previous, current))
      before = previous.plan
      after  = current.plan
      routes = Compare.inputs(before, after, None).routes
      rows  <- EitherT(coverRoutes(before, routes, budget, Symbolic.Purpose.Difference(after)))
      report <- EitherT.fromEither[IO](Compare.compare(
                  previous,
                  after,
                  budget,
                  None,
                  Migration.Coverage(rows)
                ))
    yield report

  def migrate(
      mapping: Migration,
      module: Name,
      budget: Int
  ): EitherT[IO, List[Problem], Migration.Result] =
    val inputs     = Compare.inputs(mapping.old, mapping.next, Some(mapping))
    val routes     = inputs.routes
    val additional = Examples.inputs(mapping.next).routes
    for
      old <-
        EitherT(coverRoutes(mapping.old, routes, budget, Symbolic.Purpose.Upgrade(mapping))).leftMap(
          List(_)
        )
      fresh <- EitherT(coverRoutes(
                 mapping.next,
                 additional,
                 budget,
                 Symbolic.Purpose.Review(mapping)
               )).leftMap(List(_))
      report <- EitherT.fromEither[IO](Migration.complete(
                  mapping,
                  module,
                  budget,
                  Migration.Coverage(old, fresh)
                ))
    yield report

  def coverRoutes(
      plan: Plan,
      routes: List[Route],
      budget: Int,
      purpose: Symbolic.Purpose
  ): IO[Either[Problem, Coverage]] =
    val typed = routes.filter(_.fields.nonEmpty)
    if typed.isEmpty then IO.pure(Right(Map.empty))
    else
      def failure(hint: String): Problem =
        plan.module.error("V202", "Z3 could not finish checking the typed inputs.", hint)
      VerifierProcess.find("z3").flatMap:
        case None => IO.pure(Left(failure("Z3 is missing. Restore the complete compiler package.")))
        case Some(binary) =>
          val command = new ProcessBuilder(binary.toString, "-in", "-smt2")
            .redirectError(ProcessBuilder.Redirect.DISCARD)
          VerifierProcess.run(command, 30.seconds): process =>
            val solver = new Session(new ProcessInterpreter(process, true) {})
            solver.cover(plan, typed, budget, purpose)
          .handleError:
            case _: java.util.concurrent.TimeoutException =>
              Left(failure("Z3 exceeded the time limit. Simplify the rules."))
            case _ => Left(failure("Check that the bundled Z3 executable is available."))

  final private class Session(interpreter: ProcessInterpreter):
    private def accepted(command: Commands.Command): Boolean =
      interpreter.eval(command).equals(CommandsResponses.Success)

    def cover(
        plan: Plan,
        routes: List[Route],
        budget: Int,
        purpose: Symbolic.Purpose
    ): Either[Problem, Coverage] =
      @tailrec
      def visit(todo: List[Route], remaining: Int, solved: Coverage): Either[Problem, Coverage] =
        todo match
          case Nil => Right(solved)
          case route :: rest =>
            val at = plan.rulesFor(route).headOption.fold(plan.module.at)(_.at)
            val result = if remaining == 0 then Right(None)
            else
              new SmtQuery.Query(plan, route, purpose).compile match
                case None          => Left("Could not encode the rule.")
                case Some(problem) => solve(problem, remaining)
            result match
              case Left(hint) =>
                Left(Problem("V202", at, s"Z3 could not finish checking ${route.label}.", hint))
              case Right(Some(cells)) =>
                visit(rest, remaining - cells.size, solved.updated(route, cells))
              // A partial route cannot certify any decision. Verify reports it as unresolved.
              case Right(None) if purpose == Symbolic.Purpose.Check =>
                visit(rest, remaining, solved)
              case Right(None) =>
                Left(Problem(
                  "V304",
                  at,
                  s"Comparing ${route.label} exceeds the input budget.",
                  s"Raise --budget above $budget."
                ))
      visit(routes, budget, Map.empty)

    private def solve(
        problem: SmtQuery.Problem,
        budget: Int
    ): Either[String, Option[Vector[Cell]]] =
      @tailrec
      def loop(
          cells: Vector[Cell],
          seen: Set[Vector[Boolean]]
      ): Either[String, Option[Vector[Cell]]] =
        interpreter.eval(Commands.CheckSat()) match
          case CommandsResponses.CheckSatStatus(status)
              if status.equals(CommandsResponses.UnsatStatus) =>
            Either.cond(cells.nonEmpty, Some(cells), "Z3 found no input for a nonempty domain.")
          case CommandsResponses.CheckSatStatus(status)
              if status.equals(CommandsResponses.SatStatus) =>
            if cells.size >= budget then Right(None)
            else
              problem.projection.flatMap(query => problem.witness(interpreter.eval(query))) match
                case Some(witness) if !seen(witness.observations) && accepted(witness.exclude) =>
                  loop(cells :+ witness.cell, seen + witness.observations)
                case _ => Left("A solver result could not be reproduced.")
          case _ => Left("Z3 did not determine whether more inputs exist.")
      if !problem.commands.forall(accepted) then Left("Z3 did not accept the input constraints.")
      else
        val answer = loop(Vector.empty, Set.empty)
        if accepted(Commands.Reset()) then answer
        else Left("Z3 did not clear the previous rule's constraints.")
