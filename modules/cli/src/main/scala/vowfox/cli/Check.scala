package vowfox.cli

import cats.effect.IO
import vowfox.convention.DiagnosticLevel as ConvDiagLevel
import vowfox.convention.Validate
import vowfox.ir.TransitionContracts
import vowfox.ir.VerifyError
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.lint.Lint
import vowfox.lint.LintDiagnostic
import vowfox.lint.LintLevel
import vowfox.parser.Builder
import vowfox.parser.Parse

import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Paths

object Check:

  def run(specFile: String, log: Logger): IO[ExitStatus] =
    withValidatedIR(specFile, log): (ir, _) =>
      IO.delay {
        log.success(
          s"$specFile: valid (${svcOperations(ir).length} operations, ${svcEntities(ir).length} entities, ${svcInvariants(ir).length} invariants)"
        )
      }.as(ExitStatus.Ok)

  private[cli] def withValidatedIR(
      specFile: String,
      log: Logger,
      invalid: List[LintDiagnostic] => IO[ExitStatus] = _ => IO.pure(ExitStatus.Violations)
  )(k: (ServiceIRFull, List[LintDiagnostic]) => IO[ExitStatus]): IO[ExitStatus] =
    load(specFile, log).flatMap:
      case Left(errors) => report(specFile, log, errors) *> invalid(errors)
      case Right(ir) =>
        val conventions =
          Validate.validateConventions(svcConventions(ir), ir) ++
            Validate.validateRoutes(ir) ++ Validate.validateSecurity(ir)
        val diagnostics = conventions.map { d =>
          val level = d.level match
            case ConvDiagLevel.Error   => LintLevel.Error
            case ConvDiagLevel.Warning => LintLevel.Warning
          LintDiagnostic("convention", level, d.message, d.span)
        } ++ Lint.run(ir)
        report(specFile, log, diagnostics) *> (
          if diagnostics.exists(_.level == LintLevel.Error) then invalid(diagnostics)
          else
            TransitionContracts.lower(ir) match
              case Right(lowered) => k(lowered, diagnostics)
              case Left(e) =>
                val error = LintDiagnostic("transition", LintLevel.Error, e.message, e.span)
                report(specFile, log, List(error)) *> invalid(diagnostics :+ error)
        )

  private[cli] def withParsedIR(specFile: String, log: Logger)(
      k: ServiceIRFull => IO[ExitStatus]
  ): IO[ExitStatus] =
    load(specFile, log).flatMap:
      case Left(errors) => report(specFile, log, errors).as(ExitStatus.Violations)
      case Right(ir)    => k(ir)

  private def report(specFile: String, log: Logger, diagnostics: List[LintDiagnostic]): IO[Unit] =
    IO.delay:
      diagnostics.foreach: d =>
        val loc = d.span.collect { case SpanT(line, col, _, _) =>
          s"$specFile:$line:$col: "
        }.getOrElse("")
        val message = s"${d.message} [${d.code}]"
        d.level match
          case LintLevel.Warning => log.warn(s"${loc}warning: $message")
          case LintLevel.Error   => log.error(s"$loc$message")

  private def load(
      specFile: String,
      log: Logger
  ): IO[Either[List[LintDiagnostic], ServiceIRFull]] =
    readSource(specFile).flatMap:
      case Left(message) =>
        IO.pure(Left(List(LintDiagnostic("read", LintLevel.Error, message, None))))
      case Right(source) =>
        val start = System.nanoTime()
        Parse.parseSpec(source).flatMap: parsed =>
          log.verbose(f"Parsed in ${(System.nanoTime() - start) / 1_000_000.0}%.0fms")
          parsed match
            case Left(VerifyError.Parse(errors)) =>
              IO.pure(Left(errors.map { e =>
                val at = SpanT(e.line, e.column, e.line, e.column)
                LintDiagnostic("parse", LintLevel.Error, e.message, Some(at))
              }))
            case Right(spec) =>
              val build = System.nanoTime()
              Builder.buildIR(spec.tree).map: built =>
                log.verbose(f"Built IR in ${(System.nanoTime() - build) / 1_000_000.0}%.0fms")
                built.left.map: e =>
                  List(LintDiagnostic(
                    "build",
                    LintLevel.Error,
                    s"Build error: ${e.message}",
                    e.span
                  ))

  private def readSource(specFile: String): IO[Either[String, String]] =
    IO.blocking(Files.readString(Paths.get(specFile)))
      .map(src => Right(src): Either[String, String])
      .handleError:
        case _: NoSuchFileException => Left(s"File not found: $specFile")
        case e                      => Left(s"Cannot read $specFile: ${e.getMessage}")

  private[cli] def testDowngradeNotice(target: String, downgrade: Boolean, log: Logger): IO[Unit] =
    if downgrade then
      IO.delay(
        log.warn(
          s"target $target does not support native test generation; skipping " +
            "(pass --no-tests to silence this warning)"
        )
      )
    else IO.unit
