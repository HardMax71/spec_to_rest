package vowfox.lint

import vowfox.convention.DiagnosticLevel
import vowfox.convention.Validate
import vowfox.ir.TransitionContracts
import vowfox.ir.generated.VowfoxGenerated.*

object Validation:
  def check(ir: ServiceIRFull)
      : Either[List[LintDiagnostic], (ServiceIRFull, List[LintDiagnostic])] =
    val conventions = Validate.validateConventions(svcConventions(ir), ir) ++
      Validate.validateRoutes(ir) ++ Validate.validateSecurity(ir)
    val diagnostics = conventions.map { d =>
      val level = d.level match
        case DiagnosticLevel.Error   => LintLevel.Error
        case DiagnosticLevel.Warning => LintLevel.Warning
      LintDiagnostic("convention", level, d.message, d.span)
    } ++ Lint.run(ir)
    if diagnostics.exists(_.level == LintLevel.Error) then Left(diagnostics)
    else
      TransitionContracts.lower(ir) match
        case Right(lowered) => Right(lowered -> diagnostics)
        case Left(e) =>
          Left(diagnostics :+ LintDiagnostic("transition", LintLevel.Error, e.message, e.span))
