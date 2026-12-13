package vowfox.lint

import munit.CatsEffectSuite
import vowfox.ir.generated.VowfoxGenerated.SpanT
import vowfox.lint.testutil.SpecFixtures

class LintIntegrationTest extends CatsEffectSuite:

  private val fixtures = List(
    "auth_service",
    "broken_decrement",
    "ecommerce",
    "powerset_demo",
    "safe_counter",
    "set_comp_demo",
    "set_ops",
    "todo_list",
    "url_shortener"
  )

  fixtures.foreach: name =>
    test(s"Lint.run is silent on fixtures/spec/$name.spec"):
      SpecFixtures.loadIR(name).map: ir =>
        val diags = Lint.run(ir)
        val detail = diags
          .map: d =>
            val line = d.span.collect { case SpanT(l, _, _, _) => l.toString }.getOrElse("?")
            s"[${d.code} L$line] ${d.message}"
          .mkString("\n")
        assert(diags.isEmpty, s"expected no diagnostics on $name; got:\n$detail")
