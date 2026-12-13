package vowfox.testgen

import vowfox.codegen.AdminModel
import vowfox.codegen.go.GoLit
import vowfox.ir.HttpMethods
import vowfox.ir.Naming
import vowfox.ir.TransitionContracts
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledOperation
import vowfox.profile.ProfiledService

// Everything that varies between the Go and TS native conformance suites, as
// data. The selection pipelines below consume it, so the two targets cannot
// drift on test selection or skip taxonomy; the per-language files keep only
// rendering.
final private[testgen] case class NativeTarget(
    tag: String,
    strategy: StrategyBackend,
    expr: ExprBackendBase,
    testNamePrefix: String
)

private[testgen] object NativeTarget:
  val Go: NativeTarget = NativeTarget("go", GoRapidStrategy, GoExprBackend, "Test_")
  val Ts: NativeTarget = NativeTarget("ts", TsFastCheckStrategy, TsExprBackend, "test_")

final private[testgen] case class NativeStepOp(
    name: String,
    pop: ProfiledOperation,
    args: List[(String, String)],
    keys: List[(String, String, Boolean)],
    guards: List[String],
    effects: List[String]
)

final private[testgen] case class NativeTrace(
    steps: List[NativeStepOp],
    invariants: List[(String, String, String)],
    observations: List[(String, String)],
    seeds: List[(String, String)],
    skips: List[TestSkip]
):
  def supported: Boolean =
    steps.nonEmpty && (invariants.nonEmpty || observations.nonEmpty || steps.exists(
      _.effects.nonEmpty
    ))

private[testgen] object NativeStateful:
  def collect(profiled: ProfiledService, t: NativeTarget): NativeTrace =
    val ir          = TransitionContracts.lower(profiled.ir).getOrElse(profiled.ir)
    val skips       = scala.collection.mutable.ListBuffer.empty[TestSkip]
    val invCtx      = TestCtx.forInvariants(ir)
    val stateNames  = irStateFieldNames(ir).toSet
    val transitions = svcTransitions(ir).flatMap(trnRules).map(trlVia).toSet
    val intKeys     = StateKeys.intKeyed(ir).toSet
    def translate(op: String, kind: String, e: expr, ctx: TestCtx): Option[String] =
      t.expr.translate(e, ctx) match
        case Translated.Emit(text) => Some(text)
        case Translated.Skip(reason, _) =>
          skips += TestSkip(op, kind, reason)
          None
    val candidates = profiled.operations.flatMap: pop =>
      val name = pop.operationName
      val inputs =
        if StubOps.isStub(profiled, pop) then Left(StubOps.skipReason(pop))
        else if pop.requiresAuth.nonEmpty then Left(StubOps.authSkipReason(pop))
        else TestFormat.inputArbs(pop, ir, t.strategy)
      inputs match
        case Left(reason) =>
          skips += TestSkip(name, "stateful_rule", reason)
          None
        case Right(args) =>
          svcOperations(ir).find(o => operName(o) == name).flatMap: op =>
            val requires = flattenAndAll(operRequires(op))
            val keys = requires.flatMap(keyExistencePair).collect:
              case (arg, state) if stateNames(state) && args.exists(_._1 == arg) =>
                (arg, state, intKeys(state))
            val ctx = TestCtx.fromOperation(
              op,
              ir,
              CaptureMode.PreState,
              StubOps.bareBodyOutput(pop, op),
              pop.dafnyMethod.isDefined
            )
            def clauses(label: String, expressions: List[expr]): List[String] =
              expressions.zipWithIndex.flatMap((e, i) =>
                translate(name, s"stateful_$label[$i]", e, ctx)
              )
            val guards     = if transitions(name) then clauses("requires", requires) else Nil
            val effects    = if transitions(name) then clauses("ensures", operEnsures(op)) else Nil
            val incomplete = guards.size != requires.size || effects.size != operEnsures(op).size
            if transitions(name) && incomplete then
              skips += TestSkip(
                name,
                "stateful_rule",
                "cannot evaluate the complete transition contract"
              )
              None
            else Some(NativeStepOp(name, pop, args, keys.distinct, guards, effects))

    val invariants = svcInvariants(ir).zipWithIndex.flatMap: (inv, idx) =>
      val name = TestFormat.invName(inv, idx)
      translate("<invariants>", s"stateful_invariant[$name]", invBody(inv), invCtx)
        .map(text => (name, TestFormat.prettyOneLine(invBody(inv)), text))
    val temporal = svcTemporals(ir).flatMap: decl =>
      val name  = tmpName(decl)
      val label = s"stateful_temporal[$name]"
      tmpBody(decl) match
        case TbAlways(e) =>
          translate("<temporals>", label, e, invCtx).map(text => (name, false, e, text))
        case TbEventually(e) =>
          translate("<temporals>", label, e, invCtx).map(text => (name, true, e, text))
        case _ =>
          skips += TestSkip(
            "<temporals>",
            label,
            "a finite sample cannot establish fairness or an unsupported temporal expression"
          )
          None
    val always = temporal.collect { case (name, false, e, text) =>
      (name, s"always(${TestFormat.prettyOneLine(e)})", text)
    }
    val observations = temporal.collect { case (name, true, _, text) => (name, text) }
    val bindings =
      svcOperations(ir).map(op => operName(op) -> AdminModel.seedBindings(op, ir)).toMap
    val enabled = candidates.filter(s => transitions(s.name))
    val rows    = enabled.flatMap(s => bindings.getOrElse(s.name, Nil))
    val seedable = if svcInvariants(ir).nonEmpty then Nil
    else
      rows.map(_.entity).distinct.flatMap: entity =>
        val strategy = Strategies.specForEntity(entity, ir, t.strategy)
        Option.when(strategy.skipped.isEmpty && entInvariants(entity).isEmpty)(
          entName(entity) -> t.strategy.call(strategy.functionName)
        )
    val steps = candidates.filter: step =>
      val required = bindings.getOrElse(step.name, Nil)
      val oneKeyPerEntity =
        required.groupBy(r => entName(r.entity)).values.forall(_.map(_.input).distinct.size == 1)
      val allowed = !transitions(step.name) || (required.nonEmpty && oneKeyPerEntity &&
        required.forall(row => seedable.exists(_._1 == entName(row.entity))))
      if !allowed then
        skips += TestSkip(
          step.name,
          "stateful_rule",
          if !oneKeyPerEntity then "cannot seed multiple keys for the same transition entity"
          else "cannot seed the required transition rows while preserving all invariants"
        )
      allowed
    val used = steps.filter(s => transitions(s.name))
      .flatMap(s => bindings.getOrElse(s.name, Nil)).map(r => entName(r.entity)).toSet
    val seeds =
      seedable.collect { case (name, draw) if used(name) => Naming.toSnakeCase(name) -> draw }
    NativeTrace(steps, invariants ++ always, observations, seeds, skips.toList)

// Structural-lite selection shared by the native structural emitters: every
// non-stub operation with generatable inputs becomes a no-5xx fuzz test.
// Python `Structural` stays the byte-identical oracle.
private[testgen] object NativeStructural:

  def emitFor(profiled: ProfiledService, t: NativeTarget)(
      buildTest: (ProfiledOperation, List[(String, String)]) => GeneratedTest
  ): BehavioralOutput =
    val ir = profiled.ir
    val collected = profiled.operations.map: pop =>
      if StubOps.isStub(profiled, pop) then
        Left(TestSkip(pop.operationName, "structural", StubOps.skipReason(pop)))
      else
        TestFormat.inputArbs(pop, ir, t.strategy) match
          case Left(reason) =>
            Left(TestSkip(pop.operationName, "structural", reason))
          case Right(arbs) =>
            Right(buildTest(pop, arbs))
    BehavioralOutput(
      tests = collected.collect { case Right(gt) => gt },
      skips = collected.collect { case Left(sk) => sk }
    )

private[testgen] object GoRender:

  def requestCall(pop: ProfiledOperation, ref: String => String): String =
    val ep     = pop.endpoint
    val method = HttpMethods.lower(ep.method)
    val pathExpr =
      if ep.pathParams.isEmpty then GoLit.str(ep.path)
      else
        val names = scala.collection.mutable.ListBuffer.empty[String]
        val tmpl = "\\{([^}]+)\\}".r.replaceAllIn(
          ep.path,
          m =>
            names += m.group(1)
            "%v"
        )
        s"fmt.Sprintf(${GoLit.str(tmpl)}, ${names.map(ref).mkString(", ")})"
    val target =
      if ep.queryParams.isEmpty then pathExpr
      else
        val pairs =
          ep.queryParams.map(p => s"${GoLit.str(p.name)}, ${ref(p.name)}").mkString(", ")
        s"withQuery($pathExpr, $pairs)"
    val bodyExpr =
      if ep.bodyParams.isEmpty then ""
      else
        val pairs = ep.bodyParams.map(p => s"${GoLit.str(p.name)}: ${ref(p.name)}").mkString(", ")
        s", map[string]any{$pairs}"
    s"client.$method($target$bodyExpr)"

  def module(bodies: String): String =
    val extra = if bodies.contains("os.OpenFile(") then List("\t\"os\"") else Nil
    val stdlib =
      extra ++ (if bodies.contains("fmt.") then List("\t\"fmt\"") else Nil) :+ "\t\"testing\""
    val thirdParty = if bodies.contains("rapid.") then List("\t\"pgregory.net/rapid\"") else Nil
    val importBlock =
      if thirdParty.isEmpty then stdlib.mkString("\n")
      else stdlib.mkString("\n") + "\n\n" + thirdParty.mkString("\n")
    val sb = new StringBuilder
    sb.append("//go:build conformance\n\n")
    sb.append("// Auto-generated by vowfox. Do not edit by hand.\n\n")
    sb.append("package tests\n\n")
    sb.append(s"import (\n$importBlock\n)\n\n")
    sb.append(bodies)
    sb.toString

private[testgen] object TsRender:

  val Header: String =
    "// Auto-generated by vowfox. Do not edit by hand.\n" +
      "/* eslint-disable @typescript-eslint/no-explicit-any */\n"

  val NumRunsPreamble: String =
    "const _RUNS: Record<string, number> = " +
      "{ smoke: 20, thorough: 100, exhaustive: 500 };\n" +
      "const NUM_RUNS = _RUNS[process.env.VOWFOX_TEST_PROFILE ?? \"thorough\"] ?? 100;\n\n"

  def requestCall(pop: ProfiledOperation, ref: String => String): String =
    val ep     = pop.endpoint
    val method = HttpMethods.lower(ep.method)
    val pathExpr =
      if ep.pathParams.isEmpty then TsLit.str(ep.path)
      else
        val raw = "\\{([^}]+)\\}".r.replaceAllIn(
          ep.path,
          m => scala.util.matching.Regex.quoteReplacement(s"$${${ref(m.group(1))}}")
        )
        s"`$raw`"
    val target =
      if ep.queryParams.isEmpty then pathExpr
      else
        val pairs =
          ep.queryParams.map(p => s"${TsLit.str(p.name)}: ${ref(p.name)}").mkString(", ")
        s"withQuery($pathExpr, { $pairs })"
    val bodyExpr =
      if ep.bodyParams.isEmpty then ""
      else
        // Request bodies key by the spec's field names (snake), matching the
        // service's snake_case wire; query strings do the same.
        val pairs = ep.bodyParams
          .map(p => s"${TsLit.str(p.name)}: ${ref(p.name)}")
          .mkString(", ")
        s", { $pairs }"
    s"client.$method($target$bodyExpr)"

  def runtimeImport(scanText: String): Option[String] =
    val used = TestFormat.TsRuntimeHelpers.filter(h => scanText.contains(s"$h("))
    Option.when(used.nonEmpty)(s"import { ${used.mkString(", ")} } from \"./_runtime.js\";\n")

  def predicatesImport(ir: ServiceIRFull, scanText: String): Option[String] =
    val names =
      (svcFunctions(ir).map(fncName) ++
        svcPredicates(ir).map(prdName)).distinct.sorted
        .filter(n => scanText.contains(s"$n("))
    Option.when(names.nonEmpty)(s"import { ${names.mkString(", ")} } from \"./_predicates.js\";\n")

  def strategiesImport(ir: ServiceIRFull, scanText: String): Option[String] =
    val names =
      Strategies.forIR(ir, TsFastCheckStrategy).map(_.functionName).distinct.sorted
        .filter(n => scanText.contains(s"$n("))
    val strategyLine =
      Option.when(names.nonEmpty)(
        s"import { ${names.mkString(", ")} } from \"./_strategies.js\";\n"
      )
    val redactLine =
      Option.when(scanText.contains("redact("))(
        "import { redact } from \"./_redaction.js\";\n"
      )
    (strategyLine, redactLine) match
      case (None, None) => None
      case (a, b)       => Some(a.getOrElse("") + b.getOrElse(""))
