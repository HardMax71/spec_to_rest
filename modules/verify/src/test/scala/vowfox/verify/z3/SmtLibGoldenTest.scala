package vowfox.verify.z3

import munit.CatsEffectSuite
import vowfox.parser.testutil.SpecFixtures

import java.nio.file.Path as JPath
import java.nio.file.Paths

class SmtLibGoldenTest extends CatsEffectSuite:

  private val goldenDir: JPath = Paths.get("fixtures/golden/smt")

  private val translatableFixtures: List[String] = List(
    "broken_decrement",
    "broken_url_shortener",
    "convention_errors",
    "dead_op",
    "safe_counter",
    "set_ops",
    "unreachable_op",
    "unsat_invariants",
    "url_shortener"
  )

  translatableFixtures.foreach: name =>
    test(s"SMT-LIB matches golden — $name"):
      for
        ir      <- SpecFixtures.loadIR(name)
        scriptE <- Translator.translate(ir)
        script = scriptE.fold(
                   err => fail(s"Translator.translate failed for $name: ${err.message}"),
                   identity
                 )
        emitted = SmtLib.renderSmtLib(script, timeoutMs = Some(30_000L))
        _      <- SpecFixtures.checkGolden(goldenDir.resolve(s"$name.smt2"), emitted)
      yield ()
