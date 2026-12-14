package vowfox.testgen

import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledService

// TypeScript rendering for the shared NativeStateful selection (vitest +
// fast-check): random operation sequences against the live service, global
// invariants asserted after every step. Python `Stateful` stays the
// byte-identical oracle.
object TsStateful:

  def emitFor(profiled: ProfiledService): StatefulOutput =
    val trace = NativeStateful.collect(profiled, NativeTarget.Ts)
    val file =
      if trace.supported then renderModule(profiled.ir, trace) else skipPlaceholder(profiled.ir)
    StatefulOutput(file, trace.skips)

  private def dispatch(s: NativeStepOp): String =
    val sb = new StringBuilder
    sb.append(s"    case ${TsLit.str(s.name)}: {\n")
    def line(text: String): Unit =
      sb.append(s"      $text\n")
      ()
    s.args.foreach: (name, _) =>
      line(s"let $name = step.$name;")
    s.keys.foreach: (key, state, isInt) =>
      val selected = if isInt then "Number(keys[0])" else "keys[0]"
      line(
        s"{ const keys = Object.keys(preState[${TsLit.str(state)}] ?? {}).sort(); if (keys.length) $key = $selected; }"
      )
    line(s"const response = await ${TsRender.requestCall(s.pop, identity)};")
    line("if (response.status >= 500) throw new Error('server error during sequence');")
    line("const postState = stateSnapshot(await (await client.get('/admin/state')).json()) as any;")
    val success = s"response.status === ${s.pop.endpoint.successStatus}"
    if s.guards.nonEmpty then
      val condition = s.guards.map(expr => s"Boolean($expr)").mkString(" && ")
      line(
        s"if (($condition) !== ($success)) throw new Error('transition outcome disagrees with guard');"
      )
    if s.effects.nonEmpty then
      line(s"if ($success) {")
      line("  const responseData = (await response.json()) as any;")
      s.effects.foreach: effect =>
        line(
          s"  if (!($effect)) throw new Error(${TsLit.str("transition postcondition failed: " + s.name)});"
        )
      line(
        "} else if (!_eq(preState, postState)) throw new Error('rejected transition changed state');"
      )
    line("return postState;")
    sb.append("    }\n")
    sb.toString

  private def renderModule(ir: ServiceIRFull, trace: NativeTrace): String =
    val stepArbs = trace.steps.map: s =>
      val fields =
        (("op", s"fc.constant(${TsLit.str(s.name)})") :: s.args).map((k, v) => s"$k: $v").mkString(
          ", "
        )
      s"          fc.record({ $fields })"
    val body = new StringBuilder
    body.append("async function dispatch(step: any): Promise<any> {\n")
    body.append("  const preState = step.prior;\n  switch (step.op) {\n")
    trace.steps.foreach(step => body.append(dispatch(step)))
    body.append("    default: throw new Error('unknown step');\n  }\n}\n\n")
    val name =
      TsLit.str(s"${svcName(ir)} stateful invariants hold under random operation sequences")
    body.append(s"test($name, async () => {\n")
    body.append("  await fc.assert(\n    fc.asyncProperty(\n")
    trace.seeds.foreach((_, draw) => body.append(s"      $draw,\n"))
    body.append("      fc.array(\n        fc.oneof(\n")
    body.append(stepArbs.mkString(",\n"))
    body.append("\n        ),\n        { minLength: 1, maxLength: STEP_COUNT },\n      ),\n")
    val params = (trace.seeds.indices.map(i => s"fixture$i") :+ "steps").mkString(", ")
    body.append(s"      async ($params) => {\n")
    body.append(
      "        if ((await client.post(\"/admin/reset\")).status !== 204) throw new Error('reset failed');\n"
    )
    trace.seeds.zipWithIndex.foreach: (seed, i) =>
      val path = TsLit.str("/admin/seed/" + seed._1)
      body.append(
        s"        if ((await client.post($path, fixture$i)).status !== 201) throw new Error('seed failed');\n"
      )
    body.append(
      "        let postState = stateSnapshot(await (await client.get('/admin/state')).json()) as any;\n"
    )
    trace.observations.zipWithIndex.foreach: (obs, i) =>
      body.append(s"        let seen$i = Boolean(${obs._2});\n")
    body.append(
      "        for (const step of steps) {\n          postState = await dispatch({ ...step, prior: postState });\n"
    )
    trace.invariants.foreach: (name, pretty, text) =>
      val message = TsLit.str(s"invariant violated: $name ($pretty)")
      body.append(s"          if (!($text)) throw new Error($message);\n")
    trace.observations.zipWithIndex.foreach: (obs, i) =>
      body.append(s"          seen$i ||= Boolean(${obs._2});\n")
    body.append("        }\n")
    trace.observations.zipWithIndex.foreach: (obs, i) =>
      body.append(
        s"        console.info(${TsLit.str("eventually " + obs._1 + " observed:")}, seen$i);\n"
      )
    body.append("      },\n    ),\n    { numRuns: NUM_RUNS },\n  );\n});\n")
    val text = body.toString
    val sb   = new StringBuilder
    sb.append(TsRender.Header)
    sb.append(
      "import { test } from \"vitest\";\nimport fc from \"fast-check\";\nimport { client } from \"./_client.js\";\n"
    )
    TsRender.runtimeImport(text).foreach(sb.append)
    TsRender.predicatesImport(ir, text).foreach(sb.append)
    TsRender.strategiesImport(ir, text).foreach(sb.append)
    sb.append(
      "\nconst _RUNS: Record<string, number> = { smoke: 10, thorough: 25, exhaustive: 75 };\n"
    )
    sb.append(
      "const _STEPS: Record<string, number> = { smoke: 8, thorough: 20, exhaustive: 40 };\n"
    )
    sb.append("const _P = process.env.VOWFOX_TEST_PROFILE ?? \"thorough\";\n")
    sb.append("const NUM_RUNS = _RUNS[_P] ?? 25;\nconst STEP_COUNT = _STEPS[_P] ?? 20;\n\n")
    sb.append(text)
    sb.toString

  private def skipPlaceholder(ir: ServiceIRFull): String =
    s"""|// Auto-generated by vowfox. Do not edit by hand.
        |//
        |// No native stateful test could be built for ${svcName(ir)}: every operation is a
        |// fail-loud stub / has untranslatable inputs, or no global invariant is
        |// black-box assertable. See tests/_testgen_skips.json for the reasons.
        |import { test } from "vitest";
        |
        |test.skip("${svcName(
         ir
       )} stateful: no assertable rules/invariants (see _testgen_skips.json)", () => {});
        |""".stripMargin
