package vowfox.testgen

import cats.syntax.all.*
import vowfox.codegen.AdminModel
import vowfox.ir.Naming
import vowfox.ir.TransitionContracts
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledOperation
import vowfox.profile.ProfiledService

final private[testgen] case class NativeFixture(
    args: List[(String, String)],
    seeds: List[AdminModel.SeedBinding] = Nil,
    values: List[(SeedPlan.Slot, String)] = Nil,
    checks: List[String] = Nil
)

private[testgen] enum ExpectedStatus derives CanEqual:
  case Success, MissingKey, Conflict

final private[testgen] case class NativeCase(
    test: PositiveTestSpec,
    setup: NativeFixture,
    status: ExpectedStatus
)

private[testgen] object NativeBehavioral:
  private type Result = Either[TestSkip, GeneratedTest]
  private type Render = NativeCase => GeneratedTest

  def emitFor(profiled: ProfiledService, t: NativeTarget)(render: Render): BehavioralOutput =
    val ir      = profiled.ir
    val lowered = TransitionContracts.lower(ir).getOrElse(ir)
    val collected = Behavioral.forOperations(profiled, lowered): (pop, op) =>
      Operation(op, pop, lowered, t, render).tests
    Behavioral.output(collected)

  private class Operation(
      op: operation_decl,
      pop: ProfiledOperation,
      ir: ServiceIRFull,
      t: NativeTarget,
      render: Render
  ):
    private val name   = operName(op)
    private val prefix = t.testNamePrefix + Naming.toSnakeCase(name)
    private val inputs = TestFormat.inputArbs(pop, ir, t.strategy)
    private val ctx = TestCtx.fromOperation(
      op,
      ir,
      CaptureMode.PreState,
      StubOps.bareBodyOutput(pop, op),
      pop.dafnyMethod.isDefined
    )
    private val needsRows        = operRequires(op).exists(e => free_vars(e).exists(ctx.stateFields))
    private val invariantContext = TestCtx.forInvariants(ir)
    private val rows             = AdminModel.seedBindings(op, ir)

    private def translate(e: expr, context: TestCtx): Either[String, String] =
      t.expr.translate(e, context) match
        case Translated.Emit(value)     => Right(value)
        case Translated.Skip(reason, _) => Left(reason)

    private def fixture(plan: SeedPlan): Either[String, NativeFixture] =
      val bound = plan.rows.map(_.input).toSet ++ plan.assignments.keys.collect {
        case SeedPlan.Slot.Input(n) => n
      }
      val strategies = plan.rows.map(r => Strategies.specForEntity(r.entity, ir, t.strategy))
      val skipped    = strategies.flatMap(_.skipped)
      for
        _ <- Either.cond(skipped.isEmpty, (), skipped.mkString(", "))
        _ <- Either.cond(
               plan.rows.forall(r => entInvariants(r.entity).isEmpty),
               (),
               "entity invariants need a row repair strategy"
             )
        _ <- Either.cond(
               plan.rows.map(_.state).distinct.size == plan.rows.size,
               (),
               "multiple rows in the same table require distinct generated keys"
             )
        args <- inputs
        values <-
          plan.assignments.toList.traverse((slot, value) => translate(value, ctx).map(slot -> _))
        checks <- plan.checks.traverse(translate(_, ctx))
        invariants <- svcInvariants(ir).traverse(inv =>
                        translate(invBody(inv), invariantContext.withCapture(CaptureMode.PreState))
                      )
      yield
        val draws =
          strategies.zipWithIndex.map((s, i) => s"fixture$i" -> t.strategy.call(s.functionName))
        NativeFixture(
          args.filterNot((n, _) => bound(n)) ++ draws,
          plan.rows,
          values,
          checks ++ invariants
        )

    private val positive =
      if needsRows then SeedPlan.derive(op, ir).flatMap(fixture)
      else inputs.map(args => NativeFixture(args))

    private def check(kind: String, suffix: String, clause: expr, context: TestCtx): Result =
      (for
        setup <- positive
        text  <- translate(clause, context)
      yield render(NativeCase(
        PositiveTestSpec(
          s"${prefix}_$suffix",
          s"$kind: ${TestFormat.prettyOneLine(clause)}",
          setup.args,
          pop,
          text,
          nonTrivialRequires = !needsRows && operRequires(op).exists(!isTrueLit(_))
        ),
        setup,
        ExpectedStatus.Success
      ))).map(_.covering(name, kind)).left.map(TestSkip(name, kind, _))

    private def negative(index: Int, atom: expr): Result =
      val kind = s"requires[$index]"
      def test(suffix: String, setup: NativeFixture, status: ExpectedStatus): GeneratedTest =
        val spec = PositiveTestSpec(
          s"${prefix}_negative_$suffix",
          s"$kind: ${TestFormat.prettyOneLine(atom)}",
          setup.args,
          pop,
          "_eq(preState, postState)",
          false
        )
        render(NativeCase(spec, setup, status))
      val result = keyExistencePair(atom) match
        case Some((input, state)) if ctx.inputs(input) && ctx.stateFields(state) =>
          inputs.map(args =>
            test(s"${input}_not_in_$state", NativeFixture(args), ExpectedStatus.MissingKey)
          )
        case _ if !needsRows =>
          Left(s"no negative input strategy for ${TestFormat.prettyOneLine(atom)}")
        case _ =>
          val statusFields = TransitionContracts.grouped(ir)
            .filter(td => trnRules(td).exists(r => trlVia(r) == name)).map(trnField)
          val label =
            if allSubexprs(atom).exists {
                case FieldAccessF(_, field, _) => statusFields.contains(field)
                case _                         => false
              }
            then "illegal_status"
            else "guard"
          positive.flatMap(_ => SeedPlan.derive(op, ir, Some(atom))).flatMap(fixture)
            .map(setup => test(s"${label}_$index", setup, ExpectedStatus.Conflict))
      result.map(_.covering(name, kind)).left.map(TestSkip(name, kind, _))

    private def transition(td: transition_decl, r: transition_rule): Result =
      val kind    = s"transition[${trlFrom(r)}_to_${trlTo(r)}]"
      val related = rows.find(row => entName(row.entity) == trnEntity(td))
      val edges   = trnRules(td).count(x => trlVia(x) == name)
      related match
        case None => Left(TestSkip(name, kind, "no unique row binding for the transition"))
        case Some(_) if edges != 1 =>
          Left(TestSkip(name, kind, "multiple possible transitions need edge-specific inputs"))
        case Some(row) =>
          val bucket = IdentifierF(row.state, None)
          val entry  = IndexF(bucket, IdentifierF(row.input, None), None)
          val assertion = BinaryOpF(
            BEq(),
            FieldAccessF(entry, trnField(td), None),
            StringLitF(trlTo(r), None),
            None
          )
          check(
            kind,
            s"transition_${trlFrom(r).toLowerCase}_to_${trlTo(r).toLowerCase}",
            assertion,
            invariantContext.copy(inputs = ctx.inputs)
          )

    def tests: List[Result] =
      val ensures = Behavioral.ensuresTests(
        pop,
        op,
        ir,
        Set.empty,
        t.expr,
        t.testNamePrefix,
        prepared = needsRows
      )(
        positive.map(_.args)
      )(spec =>
        render(NativeCase(
          spec.copy(nonTrivialRequires = spec.nonTrivialRequires && !needsRows),
          positive.getOrElse(NativeFixture(spec.arbs)),
          ExpectedStatus.Success
        ))
      )
      val negatives = flattenAndAll(operRequires(op)).distinctBy(stripSpans).zipWithIndex.collect:
        case (atom, index) if !isTrueLit(atom) => negative(index, atom)
      val invariants = svcInvariants(ir).zipWithIndex.map: (inv, idx) =>
        val label = TestFormat.invName(inv, idx)
        check(
          s"invariant[$label]",
          s"invariant_${Naming.toSnakeCase(label)}",
          invBody(inv),
          invariantContext
        )
      val always = svcTemporals(ir).flatMap: temporal =>
        tmpBody(temporal) match
          case TbAlways(e) => List(check(
              s"temporal[${tmpName(temporal)}]",
              s"temporal_${Naming.toSnakeCase(tmpName(temporal))}",
              e,
              invariantContext
            ))
          case _ => Nil
      val transitions = TransitionContracts.grouped(ir).flatMap: td =>
        trnRules(td).filter(r => trlVia(r) == name).map(transition(td, _))
      ensures ++ negatives ++ invariants ++ always ++ transitions
