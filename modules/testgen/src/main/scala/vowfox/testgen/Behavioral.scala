package vowfox.testgen

import vowfox.ir.Naming
import vowfox.ir.generated.VowfoxGenerated
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledOperation
import vowfox.profile.ProfiledService

final case class GeneratedTest(
    name: String,
    body: String,
    skipReason: Option[String] = None,
    clause: Option[String] = None
):
  private[testgen] def covering(operation: String, kind: String): GeneratedTest =
    copy(clause = Some(s"$operation.$kind"))

final case class TestSkip(operation: String, kind: String, reason: String)

final private[testgen] case class PositiveTestSpec(
    name: String,
    docstring: String,
    arbs: List[(String, String)],
    pop: ProfiledOperation,
    assertion: String,
    nonTrivialRequires: Boolean
)

final case class BehavioralOutput(
    tests: List[GeneratedTest],
    skips: List[TestSkip]
)

@SuppressWarnings(Array("org.wartremover.warts.Return", "org.wartremover.warts.OptionPartial"))
object Behavioral:

  def emitFor(profiled: ProfiledService): BehavioralOutput =
    val ir         = profiled.ir
    val transition = StateMachineTests.transitionEmission(profiled, ir)
    val perOp      = forOperations(profiled, ir)((pop, op) => testsForOperation(pop, op, ir, transition))
    output(perOp ++ transition.results)

  private[testgen] def output(collected: List[Either[TestSkip, GeneratedTest]]): BehavioralOutput =
    BehavioralOutput(
      tests = collected.collect { case Right(t) => t },
      skips = collected.collect { case Left(s) => s }
    )

  private[testgen] def forOperations(profiled: ProfiledService, ir: ServiceIRFull)(
      run: (ProfiledOperation, operation_decl) => List[Either[TestSkip, GeneratedTest]]
  ): List[Either[TestSkip, GeneratedTest]] =
    profiled.operations.flatMap: pop =>
      if StubOps.isStub(profiled, pop) then
        List(Left(TestSkip(pop.operationName, "operation", StubOps.skipReason(pop))))
      else if pop.requiresAuth.nonEmpty then
        List(Left(TestSkip(pop.operationName, "operation", StubOps.authSkipReason(pop))))
      else
        svcOperations(ir).find(o => operName(o) == pop.operationName).toList.flatMap(run(pop, _))

  private def testsForOperation(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      ir: ServiceIRFull,
      transition: StateMachineTests.TransitionEmissionResult
  ): List[Either[TestSkip, GeneratedTest]] =
    val coveredByTransit = transition.coveredOps
    val guarded          = transition.guarded.get(operName(opDecl))
    val isTransition =
      svcTransitions(ir).exists(t => trnRules(t).exists(r => trlVia(r) == operName(opDecl)))
    val state     = irStateFieldNames(ir).toSet
    val needsRows = !isTransition && operRequires(opDecl).exists(e => free_vars(e).exists(state))
    val fixture =
      guarded.map(_.fixture).orElse(Option.when(needsRows)(PythonFixture.prepare(pop, opDecl, ir)))
    val ensures =
      ensuresTests(pop, opDecl, ir, coveredByTransit, ExprToPython, "test_", fixture.isDefined)(
        fixture.fold(inputArgList(pop, ir))(_.map(_.args))
      )(spec => buildPositiveTest(spec, fixture.flatMap(_.toOption)))
    val negatives = negativeTests(pop, opDecl, ir, guarded.fold(Set.empty[expr])(_.conditions))
    val invs      = invariantTests(pop, opDecl, ir, coveredByTransit, fixture)
    val temps     = temporalTests(pop, opDecl, ir, coveredByTransit, fixture)
    ensures ++ negatives ++ invs ++ temps

  private[testgen] def stateDepSkipReason(opName: String, coveredByTransit: Set[String]): String =
    if coveredByTransit.contains(opName) then
      "state-dependent precondition; covered by transition tests (M5.9)"
    else
      "state-dependent precondition; positive ensures/invariant tests are covered by stateful tests (M5.2) for ops bundled into the state machine; the single-shot behavioral test would need explicit pre-seeding"

  private[testgen] val aggregateEqualitySkipReason: String =
    "ensures equates a collection output to a set-builder over state; the HTTP black-box " +
      "cannot faithfully assert aggregate equality (set vs list ordering, admin-state " +
      "row shape vs read-schema shape, unhashable row dicts). Aggregate behavior is " +
      "covered by the stateful and structural layers."

  // `<collectionOutput> = { x in dom | pred }` (either orientation) cannot be checked by
  // comparing the JSON response to a Python set built from the admin-state projection —
  // the element shapes and container types differ irreconcilably black-box. Skip honestly
  // rather than emit an assertion that can never hold.
  private[testgen] def isAggregateEqualityOverState(
      clause: expr,
      opDecl: operation_decl
  ): Boolean =
    val collOutputs = operOutputs(opDecl)
      .filter(p => isCollectionType(prmType(p)))
      .map(prmName)
      .toSet
    def refsCollOutput(e: expr): Boolean = e match
      case IdentifierF(n, _) => collOutputs.contains(n)
      case PrimeF(inner, _)  => refsCollOutput(inner)
      case PreF(inner, _)    => refsCollOutput(inner)
      case _                 => false
    def isComprehension(e: expr): Boolean = e match
      case _: SetComprehensionF => true
      case _                    => false
    clause match
      case BinaryOpF(BEq(), l, r, _) =>
        (refsCollOutput(l) && isComprehension(r)) ||
        (refsCollOutput(r) && isComprehension(l))
      case _ => false

  private[testgen] def ensuresTests(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      ir: ServiceIRFull,
      coveredByTransit: Set[String],
      backend: ExprBackend,
      testNamePrefix: String,
      prepared: Boolean = false
  )(
      inputs: => Either[String, List[(String, String)]]
  )(
      buildPositiveTest: PositiveTestSpec => GeneratedTest
  ): List[Either[TestSkip, GeneratedTest]] =
    val opSnake     = Naming.toSnakeCase(operName(opDecl))
    val stateFields = irStateFieldNames(ir).toSet
    val requiresHasStateRef =
      operRequires(opDecl).exists(e => hasPrePrime(e) || free_vars(e).exists(stateFields.contains))
    val nonTrivialRequires = operRequires(opDecl).exists(!isTrueLit(_))

    if requiresHasStateRef && !prepared then
      List(
        Left(
          TestSkip(
            operName(opDecl),
            "ensures",
            stateDepSkipReason(operName(opDecl), coveredByTransit)
          )
        )
      )
    else
      inputs match
        case Left(reason) =>
          operEnsures(opDecl).indices.toList.map(idx =>
            Left(TestSkip(operName(opDecl), s"ensures[$idx]", reason))
          )
        case Right(arbs) =>
          val ctx = TestCtx.fromOperation(
            opDecl,
            ir,
            CaptureMode.PreState,
            StubOps.bareBodyOutput(pop, opDecl),
            kernelRouted = pop.dafnyMethod.isDefined
          ).copy(helperPrefix = if backend eq ExprToPython then "_vowfox_predicates." else "")
          operEnsures(opDecl).zipWithIndex.map: (clause, idx) =>
            if isAggregateEqualityOverState(clause, opDecl) then
              Left(TestSkip(
                operName(opDecl),
                s"ensures[$idx]",
                aggregateEqualitySkipReason
              ))
            else
              backend.translate(clause, ctx) match
                case Translated.Skip(reason, _) =>
                  Left(TestSkip(operName(opDecl), s"ensures[$idx]", reason))
                case Translated.Emit(text) =>
                  Right(
                    buildPositiveTest(
                      PositiveTestSpec(
                        name = s"${testNamePrefix}${opSnake}_ensures_$idx",
                        docstring = s"ensures: ${TestFormat.prettyOneLine(clause)}",
                        arbs = arbs,
                        pop = pop,
                        assertion = text,
                        nonTrivialRequires = nonTrivialRequires
                      )
                    ).covering(operName(opDecl), s"ensures[$idx]")
                  )

  private def negativeTests(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      ir: ServiceIRFull,
      guarded: Set[expr]
  ): List[Either[TestSkip, GeneratedTest]] =
    val opSnake     = Naming.toSnakeCase(operName(opDecl))
    val inputs      = operInputs(opDecl).map(prmName).toSet
    val stateFields = irStateFieldNames(ir).toSet

    flattenAndAll(operRequires(opDecl)).distinctBy(stripSpans).zipWithIndex.flatMap: (req, idx) =>
      keyExistencePair(req).filter((in, st) =>
        inputs.contains(in) && stateFields.contains(st)
      ) match
        case Some((inputName, stateName)) =>
          inputArgList(pop, ir) match
            case Left(reason) =>
              List(Left(TestSkip(operName(opDecl), s"requires[$idx]", reason)))
            case Right(strategySig) =>
              List(
                Right(
                  buildNegativeKeyTest(
                    name = s"test_${opSnake}_negative_${inputName}_not_in_${stateName}",
                    inputArgs = strategySig,
                    pop = pop,
                    inputName = inputName,
                    stateName = stateName
                  ).covering(operName(opDecl), s"requires[$idx]")
                )
              )
        case None =>
          StateMachineTests.statusRestrictionPattern(req, inputs, stateFields, ir) match
            case Some(restriction) =>
              StateMachineTests.statusRestrictionNegativeOrSkip(opDecl, pop, ir, restriction, idx)
                .toList.map(_.map(_.covering(operName(opDecl), s"requires[$idx]")))
            case None =>
              if isTrueLit(req) || guarded.contains(stripSpans(req)) then Nil
              else
                List(
                  Left(
                    TestSkip(
                      operName(opDecl),
                      s"requires[$idx]",
                      "M5.1: only `<input> in <state>` and `<state>[input].<enum-field> = <value>` requires patterns get negative tests"
                    )
                  )
                )

  private def invariantTests(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      ir: ServiceIRFull,
      coveredByTransit: Set[String],
      fixture: Option[Either[String, PythonFixture]]
  ): List[Either[TestSkip, GeneratedTest]] =
    val opSnake     = Naming.toSnakeCase(operName(opDecl))
    val stateFields = irStateFieldNames(ir).toSet

    if fixture.isEmpty && operRequires(opDecl).exists(e =>
        hasPrePrime(e) || free_vars(e).exists(stateFields.contains)
      )
    then
      svcInvariants(ir).zipWithIndex.toList.map: (inv, idx) =>
        Left(
          TestSkip(
            operName(opDecl),
            s"invariant[${TestFormat.invName(inv, idx)}]",
            stateDepSkipReason(operName(opDecl), coveredByTransit)
          )
        )
    else
      val ctx =
        TestCtx.fromOperation(
          opDecl,
          ir,
          CaptureMode.PostState,
          StubOps.bareBodyOutput(pop, opDecl),
          kernelRouted = pop.dafnyMethod.isDefined
        ).copy(helperPrefix = "_vowfox_predicates.")
      fixture.fold(inputArgList(pop, ir))(_.map(_.args)) match
        case Left(reason) if fixture.isEmpty =>
          List(Left(TestSkip(operName(opDecl), "invariant_inputs", reason)))
        case Left(reason) =>
          svcInvariants(ir).zipWithIndex.map((inv, idx) =>
            Left(TestSkip(operName(opDecl), s"invariant[${TestFormat.invName(inv, idx)}]", reason))
          )
        case Right(strategySig) =>
          svcInvariants(ir).zipWithIndex.toList.map: (inv, idx) =>
            ExprToPython.translate(invBody(inv), ctx) match
              case Translated.Skip(reason, _) =>
                Left(TestSkip(
                  operName(opDecl),
                  s"invariant[${TestFormat.invName(inv, idx)}]",
                  reason
                ))
              case Translated.Emit(text) =>
                Right(
                  buildInvariantTest(
                    name =
                      s"test_${opSnake}_invariant_${Naming.toSnakeCase(TestFormat.invName(inv, idx))}",
                    docstring =
                      s"invariant ${TestFormat.invName(inv, idx)}: ${TestFormat.prettyOneLine(invBody(inv))}",
                    inputArgs = strategySig,
                    fixture = fixture.flatMap(_.toOption),
                    pop = pop,
                    assertion = text
                  ).covering(operName(opDecl), s"invariant[${TestFormat.invName(inv, idx)}]")
                )

  private def temporalTests(
      pop: ProfiledOperation,
      opDecl: operation_decl,
      ir: ServiceIRFull,
      coveredByTransit: Set[String],
      fixture: Option[Either[String, PythonFixture]]
  ): List[Either[TestSkip, GeneratedTest]] =
    val opSnake     = Naming.toSnakeCase(operName(opDecl))
    val stateFields = irStateFieldNames(ir).toSet
    val temporals   = svcTemporals(ir)
    if temporals.isEmpty then Nil
    else if fixture.isEmpty && operRequires(opDecl).exists(e =>
        hasPrePrime(e) || free_vars(e).exists(stateFields.contains)
      )
    then
      temporals.toList.map: t =>
        Left(
          TestSkip(
            operName(opDecl),
            s"temporal[${tmpName(t)}]",
            stateDepSkipReason(operName(opDecl), coveredByTransit)
          )
        )
    else
      val ctx =
        TestCtx.fromOperation(
          opDecl,
          ir,
          CaptureMode.PostState,
          StubOps.bareBodyOutput(pop, opDecl),
          kernelRouted = pop.dafnyMethod.isDefined
        ).copy(helperPrefix = "_vowfox_predicates.")
      fixture.fold(inputArgList(pop, ir))(_.map(_.args)) match
        case Left(reason) if fixture.isEmpty =>
          List(Left(TestSkip(operName(opDecl), "temporal_inputs", reason)))
        case Left(reason) =>
          temporals.map(t => Left(TestSkip(operName(opDecl), s"temporal[${tmpName(t)}]", reason)))
        case Right(strategySig) =>
          temporals.toList.flatMap: t =>
            tmpBody(t) match
              case TbAlways(arg) =>
                ExprToPython.translate(arg, ctx) match
                  case Translated.Skip(reason, _) =>
                    List(Left(TestSkip(operName(opDecl), s"temporal[${tmpName(t)}]", reason)))
                  case Translated.Emit(text) =>
                    List(
                      Right(
                        buildInvariantTest(
                          name =
                            s"test_${opSnake}_temporal_always_${Naming.toSnakeCase(tmpName(t))}",
                          docstring =
                            s"temporal always(${tmpName(t)}): ${TestFormat.prettyOneLine(arg)}",
                          inputArgs = strategySig,
                          fixture = fixture.flatMap(_.toOption),
                          pop = pop,
                          assertion = text
                        ).covering(operName(opDecl), s"temporal[${tmpName(t)}]")
                      )
                    )
              case TbEventually(_) =>
                List(
                  Left(
                    TestSkip(
                      operName(opDecl),
                      s"temporal[${tmpName(t)}]",
                      "single-shot tests cannot observe liveness; covered by stateful temporal observer"
                    )
                  )
                )
              case TbFairness(_) =>
                List(
                  Left(
                    TestSkip(
                      operName(opDecl),
                      s"temporal[${tmpName(t)}]",
                      "single calls cannot establish weak fairness; use a bounded trace query"
                    )
                  )
                )
              case TbInvalid(_) =>
                List(
                  Left(
                    TestSkip(
                      operName(opDecl),
                      s"temporal[${tmpName(t)}]",
                      "only always(P), eventually(P), fairness(op) are recognized"
                    )
                  )
                )

  private[testgen] def testHeader(
      name: String,
      docstring: String,
      inputs: List[(String, String)],
      maxExamples: Int,
      fixture: Option[PythonFixture] = None
  ): StringBuilder =
    val sb = new StringBuilder
    if inputs.nonEmpty then
      val args = inputs.map((n, strategy) => s"$n=$strategy").mkString(", ")
      sb.append(s"@given($args)\n")
      sb.append(
        s"@settings(max_examples=$maxExamples, suppress_health_check=[HealthCheck.function_scoped_fixture])\n"
      )
    val signature = inputs.map(_._1).mkString(", ")
    sb.append(s"@_sampled\ndef $name($signature):\n")
    sb.append(s"    \"\"\"${TestFormat.escapeDocstring(docstring)}\"\"\"\n")
    if fixture.isDefined then
      sb.append("    assert client.post(\"/admin/reset\").status_code == 204\n")
    else sb.append("    client.post(\"/admin/reset\")\n")
    fixture.foreach(_.setup.foreach(line => sb.append(s"    $line\n")))
    sb.append("    pre_state = state_snapshot(_INT_KEYED_STATE)\n")
    fixture.foreach(_.checks.foreach(line => sb.append(s"    $line\n")))
    sb

  private def finishAssertion(
      name: String,
      sb: StringBuilder,
      assertion: String,
      message: String
  ): GeneratedTest =
    sb.append("    response_data = response.json() if response.content else {}\n")
    sb.append("    post_state = state_snapshot(_INT_KEYED_STATE)\n")
    sb.append(s"    assert $assertion, ${ExprToPython.pyString(message)}\n")
    GeneratedTest(name, sb.toString)

  private def buildPositiveTest(
      spec: PositiveTestSpec,
      fixture: Option[PythonFixture]
  ): GeneratedTest =
    val sb     = testHeader(spec.name, spec.docstring, spec.arbs, maxExamples = 20, fixture)
    val status = spec.pop.endpoint.successStatus
    sb.append(s"    response = ${TestFormat.requestCallExpr(spec.pop)}\n")
    if spec.nonTrivialRequires && fixture.isEmpty then
      sb.append(s"    assume(response.status_code == $status)\n")
    sb.append(s"    assert response.status_code == $status, response.text\n")
    finishAssertion(spec.name, sb, spec.assertion, s"ensures violated: ${spec.docstring}")

  private def buildNegativeKeyTest(
      name: String,
      inputArgs: List[(String, String)],
      pop: ProfiledOperation,
      inputName: String,
      stateName: String
  ): GeneratedTest =
    val docstring = s"requires '$inputName in $stateName' (negative): missing key returns 4xx."
    val sb        = testHeader(name, docstring, inputArgs, maxExamples = 10)
    sb.append(
      s"    assume($inputName not in pre_state.get(${ExprToPython.pyString(stateName)}, {}))\n"
    )
    sb.append(s"    response = ${TestFormat.requestCallExpr(pop)}\n")
    sb.append(
      "    assert 400 <= response.status_code < 500, " +
        s"f${'"'}expected 4xx, got {response.status_code}: {response.text}${'"'}\n"
    )
    GeneratedTest(name = name, body = sb.toString, skipReason = None)

  private def buildInvariantTest(
      name: String,
      docstring: String,
      inputArgs: List[(String, String)],
      pop: ProfiledOperation,
      assertion: String,
      fixture: Option[PythonFixture]
  ): GeneratedTest =
    val sb = testHeader(name, docstring, inputArgs, maxExamples = 10, fixture)
    sb.append(s"    response = ${TestFormat.requestCallExpr(pop)}\n")
    if fixture.isDefined then
      sb.append(
        s"    assert response.status_code == ${pop.endpoint.successStatus}, response.text\n"
      )
    else sb.append(s"    assume(response.status_code == ${pop.endpoint.successStatus})\n")
    finishAssertion(name, sb, assertion, s"invariant violated: $docstring")

  private def inputArgList(
      pop: ProfiledOperation,
      ir: ServiceIRFull
  ): Either[String, List[(String, String)]] =
    val params = pop.endpoint.pathParams ++ pop.endpoint.bodyParams ++ pop.endpoint.queryParams
    if params.isEmpty then Right(Nil)
    else
      val overrides = TestStrategyOverrides.from(ir)
      val pairs = params.map: p =>
        val ctx = StrategyCtx.OperationInput(pop.operationName, p.name)
        val expr = TestFormat.inputStrategy(pop, p.name, overrides)(Strategies.expressionFor(
          p.typeExpr,
          ir,
          ctx,
          overrides
        ))
        (p.name, expr)
      val firstSkip = pairs.collectFirst { case (n, StrategyExpr.Skip(r)) => s"input '$n': $r" }
      firstSkip match
        case Some(reason) => Left(reason)
        case None         => Right(pairs.collect { case (n, StrategyExpr.Code(t)) => (n, t) })
