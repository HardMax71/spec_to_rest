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
  private val artifact =
    Opts.flag("experimental", "Label a test module and allow unresolved checks.").as(
      Driver.Artifact.Experimental
    )
      .orElse(Opts.flag("proof", "Include an Isabelle check for the Scala decision method.").as(
        Driver.Artifact.WithProof
      ))
      .withDefault(Driver.Artifact.Decision)

  private val cli: Command[IO[Response]] =
    Command("vow", "Check, compare and build edition 1 business processes.") {
      val lock =
        Opts.subcommand("lock", "Pin the current local library versions and source hashes.") {
          source.map(Driver.lock)
        }
      val stdin = Opts.flag("stdin", "Read the main file contents from standard input.").orFalse
      val fmt = Opts.subcommand("fmt", "Format source on standard output and preserve comments.") {
        (source, Opts.flag("check", "Fail if the file would change.").orFalse, stdin).mapN(
          Driver.format
        )
      }
      val inspect =
        Opts.subcommand("inspect", "Show process types or the execution requirements of a flow.") {
          (
            Opts.argument[String]("file.vow|file.flow"),
            stdin,
            Opts.flag("requirements", "Show what the host must guarantee.").orFalse,
            budget
          )
            .mapN(Driver.inspect)
        }
      val replay = Opts.subcommand(
        "run",
        "Simulate named examples or a local history without sending requests."
      ) {
        (
          source,
          Opts.argument[String]("events.trace").orNone,
          budget,
          Opts.flag("explain", "Explain each candidate handler during ordinary event replay.").orFalse
        ).mapN(Driver.run)
      }
      val check = Opts.subcommand("check", "Check a process and its expectations.") {
        (source, budget, stdin).mapN(Driver.check)
      }
      val all = Opts.flag("all-inputs", "Cover every typed payload on accept ports.").orFalse
      val cases =
        Opts.option[Int]("cases", "Number of competing case instances.").validate(
          "Case count must be positive."
        )(_ > 0)
      val population = cases.map(n => Option(n)).orElse(
        Opts.flag("any-cases", "Check completion for every finite number of cases.").as(
          Option.empty[Int]
        )
      ).withDefault(Some(1))
      val verify =
        Opts.subcommand("verify", "Check a temporal property on all reachable configurations.") {
          (
            Opts.argument[String]("file.flow"),
            Opts.argument[String]("property"),
            budget,
            cases.withDefault(1),
            Opts.flag("proof", "Export an Isabelle check for a true property.").orFalse,
            all
          )
            .mapN(FlowFile.verify)
        }
      val explore =
        Opts.subcommand("explore", "Check completion, blocked cases and cycles for a flow.") {
          (
            Opts.argument[String]("file.flow"),
            budget,
            Opts.flag("proof", "Emit an Isabelle theory for a terminating closed graph.").orFalse,
            population,
            all
          ).mapN(FlowFile.explore)
        }
      val old     = Opts.argument[String]("old.vow")
      val current = Opts.argument[String]("new.vow")
      val mapping =
        Opts.option[String]("migration", "Check a migration file for this pair of versions.").orNone
      val diff = Opts.subcommand("diff", "Compare two processes or two flows.") {
        (
          Opts.argument[String]("old.vow|old.flow"),
          Opts.argument[String]("new.vow|new.flow"),
          budget,
          mapping,
          all
        ).mapN: (a, b, limit, file, typed) =>
          if a.endsWith(".flow") || b.endsWith(".flow") then
            if a.endsWith(".flow") && b.endsWith(".flow") && file.isEmpty then
              FlowFile.compare(a, b, limit, typed)
            else IO.pure(Response(2, "Use vow diff old.flow new.flow without --migration."))
          else if typed then IO.pure(Response(2, "Use --all-inputs with two .flow files."))
          else file.fold(Driver.diff(a, b, limit))(path => Driver.migrate(a, b, limit, path, None))
      }
      val migrate =
        Opts.subcommand("emit-migration", "Generate a verified Scala 3 converter and its tests.") {
          (old, current, budget, Opts.argument[String]("file.migration"), output).mapN:
            (a, b, limit, file, folder) => Driver.migrate(a, b, limit, file, Some(folder))
        }
      val build = Opts.subcommand("build", "Generate a Scala 3 decision or flow and its tests.") {
        (Opts.argument[String]("file.vow|file.flow"), budget, output, artifact).mapN(Driver.build)
      }
      val tests =
        Opts.subcommand("emit-tests", "Regenerate only the tests for a decision module.") {
          (Opts.argument[String]("file.vow|file.flow"), budget, output).mapN(Driver.build(
            _,
            _,
            _,
            Driver.Artifact.Tests
          ))
        }
      fmt.orElse(Commands.cases(budget)).orElse(verify).orElse(explore).orElse(lock).orElse(inspect)
        .orElse(check).orElse(
          replay
        ).orElse(diff).orElse(build).orElse(tests)
        .orElse(migrate)
    }

  private[driver] def execute(args: List[String]): IO[Response] =
    cli.parse(args) match
      case Left(help) => IO.pure(Response(if help.errors.isEmpty then 0 else 2, help.toString))
      case Right(task) => task.handleError: error =>
          val details = Option(error.getMessage).getOrElse(error.getClass.getSimpleName)
          Response(4, s"V004: $details")

  def run(args: List[String]): IO[ExitCode] =
    execute(args).flatMap: response =>
      val write = if response.status == 0 then
        IO.println(if args.headOption.contains("fmt") then response.text else response.ascii)
      else IO.blocking(System.err.println(response.ascii))
      write.as(ExitCode(response.status))
