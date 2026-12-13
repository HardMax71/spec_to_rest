package vowfox.verify.z3

import cats.effect.IO
import vowfox.ir.*
import vowfox.ir.generated.VowfoxGenerated.*

import scala.util.boundary

@SuppressWarnings(
  Array(
    "org.wartremover.warts.Var",
    "org.wartremover.warts.Return",
    "org.wartremover.warts.OptionPartial"
  )
)
object Translator extends Z3EncodingSupport with Declarations with ExpressionEncoder
    with RelationFrames
    with SmtTermBridge:

  def translate(ir: service_ir): IO[Either[VerifyError.Translator, Z3Script]] =
    IO.delay {
      boundary:
        val ctx = new TranslateCtx(summon[TranslateBoundary])
        declareBase(ctx, ir)
        for inv <- svcInvariants(ir) do emitTopLevelInvariant(ctx, inv)
        Right(finalizeScript(ctx))
    }

  def translateOperationRequires(
      ir: service_ir,
      op: operation_decl
  ): IO[Either[VerifyError.Translator, Z3Script]] =
    IO.delay {
      boundary:
        val ctx = new TranslateCtx(summon[TranslateBoundary])
        declareBase(ctx, ir)
        val env = declareOperationInputs(ctx, op)
        for req <- operRequires(op) do ctx.assertions += translateCheckedExpr(ctx, req, env)
        Right(finalizeScript(ctx))
    }

  def translateOperationEnabled(
      ir: service_ir,
      op: operation_decl
  ): IO[Either[VerifyError.Translator, Z3Script]] =
    IO.delay {
      boundary:
        val ctx = new TranslateCtx(summon[TranslateBoundary])
        declareBase(ctx, ir)
        for inv <- svcInvariants(ir) do emitTopLevelInvariant(ctx, inv)
        val env = declareOperationInputs(ctx, op)
        for req <- operRequires(op) do ctx.assertions += translateCheckedExpr(ctx, req, env)
        Right(finalizeScript(ctx))
    }

  def supportsRealizability(ir: service_ir, op: operation_decl): Boolean =
    def scalar(t: type_expr): Boolean = t match
      case NamedTypeF(n, _) => primitiveSortOf(n).isDefined ||
        svcTypeAliases(ir).exists(a => talName(a) == n && primitiveUnderlyingSort(a).isDefined)
      case _ => false
    irStateFields(ir).forall(f => scalar(stfType(f))) &&
    operOutputs(op).forall(p => scalar(prmType(p))) &&
    !preservationAssumptions(op, ir).exists(requiresAlloy)

  def translateOperationResult(
      ir: service_ir,
      op: operation_decl,
      universal: Boolean
  ): IO[Either[VerifyError.Translator, Z3Script]] =
    IO.delay {
      boundary:
        val ctx = new TranslateCtx(summon[TranslateBoundary])
        ctx.hasPostState = true
        declareBase(ctx, ir)
        svcInvariants(ir).foreach(emitTopLevelInvariant(ctx, _))
        val env = declareOperationInputs(ctx, op)
        for req <- operRequires(op) do ctx.assertions += translateCheckedExpr(ctx, req, env)
        val preCount = ctx.assertions.size
        svcState(ir).foreach(s => declareStatePostState(ctx, s))
        withStateMode(ctx, StateMode.Post, () => emitServiceFacts(ctx, ir))
        declareOperationOutputs(ctx, op, env)
        for ens <- operEnsures(op) do
          ctx.assertions += translateEnsuresClause(ctx, ens, env).withSpan(spanOf(ens))
        synthesizeFrame(ctx, svcState(ir), op, env)
        synthesizeCardinalityAxioms(ctx, svcState(ir), op)
        val script = finalizeScript(ctx)
        if !universal then Right(script)
        else
          val post = ctx.state.values.toList.collect:
            case c: StateConstInfo => Z3Binding(c.funcNamePost, c.sort)
          val outputs = ctx.outputs.toList.map(o => Z3Binding(o.funcName, o.sort))
          Right(missingResult(script, preCount, post ++ outputs))
    }

  // Free constants select one admissible input. Only the result and the next state
  // are existential, including their refinements, frame conditions and service facts.
  private def missingResult(script: Z3Script, preCount: Int, bindings: List[Z3Binding]): Z3Script =
    val (pre, post) = script.assertions.splitAt(preCount)
    val sorts       = bindings.map(b => b.name -> b.sort).toMap
    def bind(e: Z3Expr): Z3Expr = e match
      case Z3Expr.App(n, Nil, sp) if sorts.contains(n) => Z3Expr.Var(n, sorts(n), sp)
      case _                                           => e.mapChildren(bind)
    val body   = if post.isEmpty then Z3Expr.BoolLit(true) else Z3Expr.And(post.map(bind))
    val exists = if bindings.isEmpty then body else Z3Expr.Quantifier(QKind.Exists, bindings, body)
    script.copy(
      funcs = script.funcs.filterNot(f => sorts.contains(f.name)),
      assertions = pre :+ Z3Expr.Not(exists),
      artifact = script.artifact.copy(outputs = Nil, hasPostState = false)
    )

  def translateOperationPreservation(
      ir: service_ir,
      op: operation_decl,
      inv: invariant_decl
  ): IO[Either[VerifyError.Translator, Z3Script]] =
    IO.delay {
      boundary:
        val ctx = new TranslateCtx(summon[TranslateBoundary])
        ctx.hasPostState = true
        declareBase(ctx, ir)
        svcState(ir).foreach(s => declareStatePostState(ctx, s))
        withStateMode(ctx, StateMode.Post, () => emitServiceFacts(ctx, ir))
        val env = declareOperationInputs(ctx, op)
        declareOperationOutputs(ctx, op, env)
        for preInv <- svcInvariants(ir) do
          ctx.assertions += translateCheckedExpr(ctx, invBody(preInv), env)
        for req <- operRequires(op) do ctx.assertions += translateCheckedExpr(ctx, req, env)
        for ens <- operEnsures(op) do ctx.assertions += translateEnsuresClause(ctx, ens, env)
        synthesizeFrame(ctx, svcState(ir), op, env)
        synthesizeCardinalityAxioms(ctx, svcState(ir), op)
        val postInv =
          withStateMode(ctx, StateMode.Post, () => translateCheckedExpr(ctx, invBody(inv), env))
        ctx.assertions += Z3Expr.Not(postInv).withSpan(invSpan(inv))
        Right(finalizeScript(ctx))
    }
