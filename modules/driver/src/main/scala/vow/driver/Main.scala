package vow.driver

import cats.effect.ExitCode
import cats.effect.IO
import cats.effect.IOApp
import cats.syntax.all.*
import com.monovore.decline.Command
import com.monovore.decline.Opts

object Main extends IOApp:
  private val budget = Opts.option[Int]("budget", "Maximum representative inputs per analysis.")
    .withDefault(vow.Verify.DefaultBudget).validate("Budget must be positive.")(_ > 0)

  private val source = Opts.argument[String]("file.vow")
  private val output =
    Opts.option[String]("out", "Output directory (default: out).", short = "o").withDefault("out")
  private val experiment =
    Opts.flag("experimental", "Label a test module and allow unresolved checks.").orFalse.map:
      enabled => if enabled then Driver.Artifact.Experimental else Driver.Artifact.Decision

  private val cli: Command[IO[Response]] =
    Command("vow", "Check, compare and build edition 1 business processes.") {
      val check = Opts.subcommand("check", "Check a process and its expectations.") {
        (source, budget).mapN(Driver.check)
      }
      val diff = Opts.subcommand("diff", "Compare two releases, including unfinished work.") {
        (Opts.argument[String]("old.vow"), Opts.argument[String]("new.vow"), budget).mapN(
          Driver.diff
        )
      }
      val build = Opts.subcommand("build", "Generate a Scala 3 decision module.") {
        (source, budget, output, experiment).mapN(Driver.build)
      }
      val tests =
        Opts.subcommand("emit-tests", "Generate standalone Scala checks for a decision module.") {
          (source, budget, output).mapN(Driver.build(_, _, _, Driver.Artifact.Tests))
        }
      check.orElse(diff).orElse(build).orElse(tests)
    }

  private[driver] def execute(args: List[String]): IO[Response] =
    cli.parse(args) match
      case Left(help) => IO.pure(Response(if help.errors.isEmpty then 0 else 2, help.toString))
      case Right(task) => task.handleError: error =>
          val details = Option(error.getMessage).getOrElse(error.getClass.getSimpleName)
          Response(4, s"V004: $details")

  def run(args: List[String]): IO[ExitCode] =
    execute(args).flatMap: response =>
      val write = if response.status == 0 then IO.println(response.ascii)
      else IO.blocking(System.err.println(response.ascii))
      write.as(ExitCode(response.status))
