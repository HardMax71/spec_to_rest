package vowfox.cli

import cats.effect.IO
import io.circe.Json
import io.circe.syntax.EncoderOps
import vowfox.ir.VerifyError
import vowfox.verify.z3.BoundedTrace
import vowfox.verify.z3.TraceQuery
import vowfox.verify.z3.TraceReport
import vowfox.verify.z3.TraceRequest

import java.io.PrintStream

object Trace:
  def run(
      spec: String,
      request: TraceRequest,
      log: Logger,
      out: PrintStream = System.out
  ): IO[ExitStatus] =
    Check.withValidatedIR(spec, log): (ir, _, _) =>
      BoundedTrace.run(ir, request).flatMap:
        case Left(problem) =>
          val reason = problem match
            case VerifyError.Translator(msg, _) => msg
            case VerifyError.Backend(msg, _)    => msg
            case VerifyError.Build(msg, _)      => msg
            case other                          => other.toString
          IO.delay(log.error(reason)).as(ExitStatus.forVerifyError(problem))
        case Right(result) =>
          IO.blocking(out.println(render(request, result).spaces2))
            .as(if result.satisfied then ExitStatus.Ok else ExitStatus.Violations)

  private def render(request: TraceRequest, result: TraceReport): Json =
    val property = request.query match
      case TraceQuery.Reach(n)    => Some(n)
      case TraceQuery.Temporal(n) => Some(n)
      case TraceQuery.Deadlock    => None
    val path = result.path.map: p =>
      val actions = p.actions.map: a =>
        Json.obj(
          "operation" -> a.operation.asJson,
          "inputs"    -> a.inputs.asJson,
          "outputs"   -> a.outputs.asJson
        )
      Json.obj(
        "states"    -> p.states.asJson,
        "actions"   -> actions.asJson,
        "loopStart" -> p.loopStart.asJson
      )
    Json.obj(
      "backend"      -> "z3".asJson,
      "trust"        -> "bounded-best-effort".asJson,
      "scope"        -> "scalar Bool and mathematical Int".asJson,
      "steps"        -> request.steps.asJson,
      "initial"      -> request.initial.asJson,
      "query"        -> result.kind.asJson,
      "property"     -> property.asJson,
      "weakFairness" -> result.fairness.asJson,
      "outcome"      -> result.outcome.asJson,
      "trace"        -> path.asJson
    )
