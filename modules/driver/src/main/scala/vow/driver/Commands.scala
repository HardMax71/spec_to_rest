package vow.driver

import cats.effect.IO
import cats.syntax.all.*
import com.monovore.decline.Opts
import vow.driver.CaseLog.Command

private[driver] object Commands:
  def cases(budget: Opts[Int]): Opts[IO[Response]] =
    val common =
      (Opts.argument[String]("file.flow"), Opts.argument[String]("case.log"), budget).tupled
    val id      = Opts.option[String]("id", "Stable input identity.")
    val event   = Opts.argument[String]("Actor.Port.Event(...)")
    val at      = Opts.option[Long]("at", "Expected case revision.")
    val due     = Opts.option[Long]("due", "Unix time in milliseconds.")
    val request = Opts.argument[String]("request-id")
    val ready   = Opts.flag("ready", "Only requests and timers now due.").orFalse
    def action(name: String, help: String, command: Opts[Command]): Opts[IO[Response]] =
      Opts.subcommand(name, help) {
        (common, command).mapN { case ((file, path, limit), task) =>
          CaseStore(file, path, limit, task)
        }
      }
    val upgrade = Opts.subcommand(
      "upgrade",
      "Replay an existing case into a new flow file without resending work."
    ) {
      (
        Opts.argument[String]("old.flow"),
        Opts.argument[String]("new.flow"),
        Opts.argument[String]("case.log"),
        Opts.option[String]("out", "Path to a new case log."),
        budget
      ).mapN(CaseStore.upgrade)
    }
    upgrade.orElse(action(
      "post",
      "Apply an event to a durable case.",
      (id, at, event).mapN(Command.Post.apply)
    ))
      .orElse(action(
        "pending",
        "Read the case and pending work.",
        ready.map(Command.Pending.apply)
      ))
      .orElse(action(
        "ack",
        "Acknowledge delivery of one queued request.",
        request.map(Command.Ack.apply)
      ))
      .orElse(action(
        "defer",
        "Set the next delivery time.",
        (request, due).mapN(Command.Defer.apply)
      ))
      .orElse(action(
        "schedule",
        "Schedule a typed event.",
        (id, due, event).mapN(Command.Schedule.apply)
      ))
      .orElse(action("tick", "Process the earliest due timer.", Opts(Command.Tick)))
