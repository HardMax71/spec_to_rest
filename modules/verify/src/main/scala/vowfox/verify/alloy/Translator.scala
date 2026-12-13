package vowfox.verify.alloy

import cats.effect.IO
import vowfox.ir.*
import vowfox.ir.generated.VowfoxGenerated
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.verify.ServiceFacts

import scala.util.boundary

private type AlloyLabel = boundary.Label[Either[VerifyError.AlloyTranslator, Nothing]]

private def failAlloy(msg: String)(using AlloyLabel): Nothing =
  boundary.break(Left(VerifyError.AlloyTranslator(msg)))

extension (e: expr)
  private def spanOpt: Option[span_t] =
    spanOf(e)

object Translator:

  final private case class Ctx(
      ir: service_ir,
      stateFields: Map[String, type_expr],
      inputFields: Map[String, type_expr] = Map.empty,
      currentStateSig: String = "State",
      postStateSig: String = "State",
      boundVars: Set[String] = Set.empty
  )

  def translateGlobal(
      ir: service_ir,
      scope: Int
  ): IO[Either[VerifyError.AlloyTranslator, AlloyModule]] =
    IO.delay {
      boundary:
        val ctx = buildCtx(ir)
        Right(
          AlloyModule(
            name = sanitizeName(svcName(ir)),
            sigs = buildSigs(ctx),
            facts = serviceFacts(ctx) ++ invariantFacts(ctx, ir),
            commands = List(AlloyCommand("global", AlloyCommandKind.Run, "", scope))
          )
        )
    }

  enum TemporalKind derives CanEqual:
    case Always, Eventually

  final case class TemporalTranslation(kind: TemporalKind, module: AlloyModule)

  def translateTemporal(
      ir: service_ir,
      decl: temporal_decl,
      scope: Int
  ): IO[Either[VerifyError.AlloyTranslator, TemporalTranslation]] =
    IO.delay {
      boundary:
        val ctx = buildCtx(ir)
        Right(tmpBody(decl) match
          case TbAlways(arg) =>
            val body = renderExpr(ctx, arg)
            val module = AlloyModule(
              name = sanitizeName(svcName(ir)),
              sigs = buildSigs(ctx),
              facts = serviceFacts(ctx) ++ invariantFacts(ctx, ir) :+
                AlloyFact(Some(s"${tmpName(decl)}_counterexample"), s"not ($body)", tmpSpan(decl)),
              commands = List(AlloyCommand(tmpName(decl), AlloyCommandKind.Run, "", scope))
            )
            TemporalTranslation(TemporalKind.Always, module)
          case TbEventually(arg) =>
            val module = AlloyModule(
              name = sanitizeName(svcName(ir)),
              sigs = buildSigs(ctx),
              facts = serviceFacts(ctx) ++ invariantFacts(ctx, ir) :+
                AlloyFact(Some(s"${tmpName(decl)}_witness"), renderExpr(ctx, arg), tmpSpan(decl)),
              commands = List(AlloyCommand(tmpName(decl), AlloyCommandKind.Run, "", scope))
            )
            TemporalTranslation(TemporalKind.Eventually, module)
          case TbFairness(_) =>
            failAlloy(
              s"temporal '${tmpName(decl)}': fairness needs an execution. " +
                "For scalar Bool/Int models without auxiliary functions, use `vowfox trace` with an eventually property."
            )
          case TbInvalid(raw) =>
            failAlloy(
              s"temporal '${tmpName(decl)}': only 'always(P)' and 'eventually(P)' are supported in v1; got " +
                s"${raw.getClass.getSimpleName}"
            )
        )
    }

  def translateOperationRequires(
      ir: service_ir,
      op: operation_decl,
      scope: Int
  ): IO[Either[VerifyError.AlloyTranslator, AlloyModule]] =
    IO.delay {
      boundary:
        val ctx = buildCtxWithInputs(ir, op)
        Right(AlloyModule(
          name = sanitizeName(svcName(ir)),
          sigs = buildSigs(ctx),
          facts = serviceFacts(ctx) ++ requiresFacts(ctx, op),
          commands =
            List(AlloyCommand(s"${operName(op)}_requires", AlloyCommandKind.Run, "", scope))
        ))
    }

  def translateOperationEnabled(
      ir: service_ir,
      op: operation_decl,
      scope: Int
  ): IO[Either[VerifyError.AlloyTranslator, AlloyModule]] =
    IO.delay {
      boundary:
        val ctx      = buildCtxWithInputs(ir, op)
        val reqFacts = requiresFacts(ctx, op)
        Right(AlloyModule(
          name = sanitizeName(svcName(ir)),
          sigs = buildSigs(ctx),
          facts = serviceFacts(ctx) ++ invariantFacts(ctx, ir) ++ reqFacts,
          commands = List(AlloyCommand(s"${operName(op)}_enabled", AlloyCommandKind.Run, "", scope))
        ))
    }

  private def buildCtxWithInputs(ir: service_ir, op: operation_decl): Ctx =
    val stateFields = irStateFields(ir)
      .map(sf => stfName(sf) -> stfType(sf))
    val inputFields = operInputs(op).map(p => prmName(p) -> prmType(p))
    Ctx(ir, stateFields.toMap, inputFields.toMap)

  private def serviceFacts(ctx: Ctx)(using AlloyLabel): List[AlloyFact] =
    val scope = ctx.copy(inputFields = Map.empty)
    svcFacts(ctx.ir).zipWithIndex.map: (fact, index) =>
      val rendered = boundary[Either[VerifyError.AlloyTranslator, String]]:
        val body = fctBody(fact)
        ServiceFacts.stateError(ctx.ir, body).foreach(msg => failAlloy(msg))
        Right(renderExpr(scope, body))
      rendered match
        case Left(err) => boundary.break(Left(err.copy(span = fctSpan(fact))))
        case Right(text) =>
          AlloyFact(Some(s"service_${scope.currentStateSig}_$index"), text, fctSpan(fact))

  private def requiresFacts(ctx: Ctx, op: operation_decl)(using AlloyLabel): List[AlloyFact] =
    operRequires(op).zipWithIndex.map: (r, i) =>
      AlloyFact(Some(s"${operName(op)}_requires_$i"), renderExpr(ctx, r), r.spanOpt)

  private def invariantFacts(ctx: Ctx, ir: service_ir)(using AlloyLabel): List[AlloyFact] =
    svcInvariants(ir).zipWithIndex.map { case (inv, i) =>
      AlloyFact(
        Some(invName(inv).getOrElse(s"inv_$i")),
        renderExpr(ctx, invBody(inv)),
        invSpan(inv)
      )
    }

  def translateOperationPreservation(
      ir: service_ir,
      op: operation_decl,
      inv: invariant_decl,
      scope: Int
  ): IO[Either[VerifyError.AlloyTranslator, AlloyModule]] =
    transition(ir, op, Some(inv), scope)

  def translateOperationFeasibility(
      ir: service_ir,
      op: operation_decl,
      scope: Int
  ): IO[Either[VerifyError.AlloyTranslator, AlloyModule]] =
    transition(ir, op, None, scope)

  private def transition(
      ir: service_ir,
      op: operation_decl,
      target: Option[invariant_decl],
      scope: Int
  ): IO[Either[VerifyError.AlloyTranslator, AlloyModule]] =
    IO.delay {
      boundary:
        val preCtx = buildCtxWithInputs(ir, op)
        // Even an unused entity result needs a witness. Omit only unsupported
        // collection types that the postconditions never read.
        val used = free_vars_list(operEnsures(op)).toSet
        val outputs =
          operOutputs(op).filter(p => used(prmName(p)) || alloyFieldTypeOf(prmType(p)).isDefined).map(
            p => prmName(p) -> prmType(p)
          )
        operOutputs(op).find(p => preCtx.inputFields.contains(prmName(p))).foreach: p =>
          failAlloy(s"'${prmName(p)}' names both an input and an output of ${operName(op)}")
        val postCtx =
          preCtx.copy(postStateSig = "StatePost", inputFields = preCtx.inputFields ++ outputs)
        val sigs = buildPreservationSigs(postCtx)

        val invariantsPre = svcInvariants(ir).zipWithIndex.map {
          case (preInv, idx) =>
            val n = invName(preInv).getOrElse(s"inv_$idx")
            AlloyFact(Some(s"${n}_pre"), renderExpr(preCtx, invBody(preInv)), invSpan(preInv))
        }

        val opRequiresFacts = requiresFacts(preCtx, op)

        val ensuresFacts = operEnsures(op).zipWithIndex.map: (e, i) =>
          AlloyFact(Some(s"${operName(op)}_ensures_$i"), renderExpr(postCtx, e), e.spanOpt)

        val mentionedInEnsures = primedStateFields(operEnsures(op))
        val frameFacts = irStateFields(ir)
          .collect {
            case sf if !mentionedInEnsures.contains(stfName(sf)) =>
              AlloyFact(
                Some(s"frame_${stfName(sf)}"),
                s"StatePost.${stfName(sf)} = State.${stfName(sf)}",
                stfSpan(sf)
              )
          }

        val postStateCtx = preCtx.copy(currentStateSig = "StatePost")
        val postViolation = target.map: inv =>
          val name = invName(inv).getOrElse("invariant")
          AlloyFact(
            Some(s"${name}_violated_post"),
            s"not (${renderExpr(postStateCtx, invBody(inv))})",
            invSpan(inv)
          )
        val allFacts =
          serviceFacts(preCtx) ++ invariantsPre ++ opRequiresFacts ++ ensuresFacts ++
            frameFacts ++ serviceFacts(postStateCtx) ++ postViolation
        val suffix =
          target.fold("feasible")(inv => "preserves_" + invName(inv).getOrElse("invariant"))
        val cmdName = s"${operName(op)}_$suffix"
        Right(AlloyModule(
          name = sanitizeName(svcName(ir)),
          sigs = sigs,
          facts = allFacts,
          commands = List(AlloyCommand(cmdName, AlloyCommandKind.Run, "", scope))
        ))
    }

  private def resolveEntityAliases(index: IrIndex, t: type_expr): type_expr =
    def resolved(a: type_expr): type_expr =
      index.entityNameOf(a).fold(a)(n => NamedTypeF(n, None))
    t match
      case RelationTypeF(source, m, target, sp) =>
        RelationTypeF(resolved(source), m, resolved(target), sp)
      case SetTypeF(inner, sp)    => SetTypeF(resolved(inner), sp)
      case OptionTypeF(inner, sp) => OptionTypeF(resolved(inner), sp)
      case _                      => resolved(t)

  private def runLiftedSigBuild(ctx: Ctx, includeStatePost: Boolean)(using
      AlloyLabel
  ): List[AlloySig] =
    val index = ctx.ir.idx
    VowfoxGenerated.buildAlloySigs(
      needsBoolSig(ctx),
      svcEntities(ctx.ir),
      svcEnums(ctx.ir),
      ctx.stateFields.toList.map((n, t) => n -> resolveEntityAliases(index, t)),
      ctx.inputFields.toList.map((n, t) => n -> resolveEntityAliases(index, t)),
      includeStatePost
    ) match
      case Some(sigs) => sigs.map(AlloyAdapter.fromLiftedSig)
      case None =>
        failAlloy(
          "unsupported Alloy field type (supported: NamedType, Set[T], Option[T], binary relations on named types)"
        )

  private def buildPreservationSigs(ctx: Ctx)(using AlloyLabel): List[AlloySig] =
    runLiftedSigBuild(ctx, includeStatePost = true)

  private def primedStateFields(ensures: List[expr]): Set[String] =
    collectPrimedIdentifiers(ensures).toSet

  private def buildCtx(ir: service_ir): Ctx =
    val stateFields = irStateFields(ir)
      .map(sf => stfName(sf) -> stfType(sf))
    Ctx(ir, stateFields.toMap)

  private def buildSigs(ctx: Ctx)(using AlloyLabel): List[AlloySig] =
    runLiftedSigBuild(ctx, includeStatePost = false)

  private def needsBoolSig(ctx: Ctx): Boolean =
    VowfoxGenerated.needsBoolSig(
      ctx.ir,
      ctx.stateFields.toList,
      ctx.inputFields.toList
    )

  private def renderExpr(ctx: Ctx, e: expr)(using AlloyLabel): String = e match
    case BinaryOpF(op, l, r, _) => renderBinaryOp(ctx, op, l, r)
    case UnaryOpF(op, x, _) =>
      alloyUnopShape(op) match
        case _: AusNot         => s"not (${renderExpr(ctx, x)})"
        case _: AusCardinality => s"#(${renderExpr(ctx, x)})"
        case _: AusMinusZero   => s"minus[0, ${renderExpr(ctx, x)}]"
        case _: AusUnsupported =>
          failAlloy(
            "standalone powerset '^s' is only supported as a binder domain (e.g. 'some t in ^s | ...')"
          )
    case q @ QuantifierF(_, _, _, _) => renderQuantifier(ctx, q)
    case FieldAccessF(b, f, _)       => s"(${renderExpr(ctx, b)}).$f"
    case EnumAccessF(_, m, _)        => m
    case IdentifierF(name, _) =>
      classifyAlloyIdentifier(
        name,
        ctx.boundVars.toList,
        ctx.stateFields.toList,
        ctx.inputFields.toList
      ) match
        case _: AikBoundVar   => name
        case _: AikStateField => s"${ctx.currentStateSig}.$name"
        case _: AikInputField => s"Inputs.$name"
        case _: AikPlain      => name
    case PrimeF(inner, _) =>
      renderExpr(ctx.copy(currentStateSig = ctx.postStateSig), inner)
    case PreF(inner, _) =>
      renderExpr(ctx.copy(currentStateSig = "State"), inner)
    case IntLitF(v, _) => v.toString
    case BoolLitF(v, _) =>
      if v then "(True = True)" else "(True = False)"
    case StringLitF(s, _) =>
      failAlloy(s"string literal '$s' is not supported in Alloy translation")
    case SetLiteralF(Nil, _)    => "none"
    case SetLiteralF(elems, _)  => elems.map(renderExpr(ctx, _)).mkString(" + ")
    case IndexF(b, i, _)        => s"(${renderExpr(ctx, b)})[${renderExpr(ctx, i)}]"
    case CallF(callee, args, _) => renderCall(ctx, callee, args)
    case other =>
      failAlloy(s"Alloy translator does not support expression: ${other.getClass.getSimpleName}")

  private def renderBinaryOp(ctx: Ctx, op: bin_op, l: expr, r: expr)(using
      AlloyLabel
  ): String =
    val lr = renderExpr(ctx, l)
    val rr = renderExpr(ctx, r)
    alloyBinopShape(op) match
      case AbsLogical(tok)    => s"(($lr) $tok ($rr))"
      case AbsInfix(tok)      => s"($lr $tok $rr)"
      case AbsPrefixCall(tok) => s"$tok[$lr, $rr]"

  private def renderQuantifier(ctx: Ctx, q: QuantifierF)(using AlloyLabel): String =
    val bindings0 = q.b
    val hasPowersetBinder = bindings0.exists { qb =>
      qbdCollection(qb) match
        case UnaryOpF(UPower(), _, _) => true
        case _                        => false
    }
    val kindClass = alloyQuantifierClass(q.a)
    val isAll     = kindClass match { case _: AqAll => true; case _ => false }
    val isNo      = kindClass match { case _: AqNo => true; case _ => false }
    if hasPowersetBinder && isAll then
      failAlloy(
        "universal quantification over a powerset ('all t in ^s | ...') requires higher-order " +
          "reasoning that Alloy rejects as non-skolemizable. Rewrite as an existential " +
          "('some t in ^s | ...') or as a first-order statement about s (e.g. 'all x in s | ...')."
      )
    if hasPowersetBinder && isNo then
      failAlloy(
        "'no t in ^s | ...' is a negated universal over a powerset; Alloy rejects it as " +
          "higher-order for the same reason as 'all'. Rewrite to a first-order statement."
      )
    val keyword                         = alloyQuantifierKeyword(kindClass)
    val (binderParts, extraConstraints) = bindings0.map(buildBinding(ctx, _)).unzip
    val bindings                        = binderParts.mkString(", ")
    val innerCtx                        = ctx.copy(boundVars = ctx.boundVars ++ bindings0.map(qbdVar))
    val bodyInner                       = renderExpr(innerCtx, q.c)
    val extras                          = extraConstraints.flatten
    val body =
      if extras.isEmpty then bodyInner
      else
        val joiner = if isAll then " implies " else " and "
        val guard  = extras.mkString(" and ")
        s"($guard)$joiner($bodyInner)"
    s"($keyword $bindings | $body)"

  private def buildBinding(ctx: Ctx, b: quantifier_binding)(using
      AlloyLabel
  ): (String, Option[String]) =
    qbdCollection(b) match
      case UnaryOpF(UPower(), inner, _) =>
        val innerType   = domainSigName(ctx, inner)
        val containment = s"${qbdVar(b)} in ${renderExpr(ctx, inner)}"
        (s"${qbdVar(b)}: set $innerType", Some(containment))
      case IdentifierF(name, _) =>
        classifyAlloyBindingIdentifier(
          name,
          svcEntities(ctx.ir),
          svcEnums(ctx.ir),
          ctx.stateFields.toList,
          ctx.inputFields.toList
        ) match
          case AbirEntity(sn) => (s"${qbdVar(b)}: $sn", None)
          case AbirEnum(en)   => (s"${qbdVar(b)}: $en", None)
          case _: AbirStateOrInput =>
            val elem = domainSigName(ctx, qbdCollection(b))
            (s"${qbdVar(b)}: $elem", Some(s"${qbdVar(b)} in ${renderExpr(ctx, qbdCollection(b))}"))
          case _: AbirPlain => (s"${qbdVar(b)}: $name", None)
      case _ =>
        (s"${qbdVar(b)}: ${renderExpr(ctx, qbdCollection(b))}", None)

  private def domainSigName(ctx: Ctx, e: expr)(using AlloyLabel): String =
    VowfoxGenerated.domainSigNameAlloy(
      e,
      ctx.stateFields.toList,
      ctx.inputFields.toList,
      svcEntities(ctx.ir),
      svcEnums(ctx.ir)
    ) match
      case Some(n) => n
      case None =>
        failAlloy(
          "powerset binder domain must be an identifier referring to an entity or set-typed state"
        )

  private def renderCall(ctx: Ctx, callee: expr, args: List[expr])(using
      AlloyLabel
  ): String =
    callee match
      case IdentifierF(RelationClosure.name, _) =>
        args match
          case List(IdentifierF(field, _), source)
              if !ctx.boundVars(field) && ctx.stateFields.get(field).flatMap(
                RelationClosure.graphType(_, ctx.ir)
              ).isDefined =>
            s"((${renderExpr(ctx, source)}).^(${ctx.currentStateSig}.$field))"
          case _ => failAlloy(
              "closure expects a state relation between entities of the same type and a starting entity"
            )
      case IdentifierF(name, _) =>
        val rendered = args.map(renderExpr(ctx, _)).mkString(", ")
        s"$name[$rendered]"
      case _ =>
        failAlloy(s"Alloy translator only supports identifier-called functions; got $callee")

  private def sanitizeName(name: String): String =
    name.filter(c => c.isLetterOrDigit || c == '_')
