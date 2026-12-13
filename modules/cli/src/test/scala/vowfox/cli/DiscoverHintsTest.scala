package vowfox.cli

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.synth.DafnyCli

class DiscoverHintsTest extends CatsEffectSuite:
  test("a missing local repair pair is invalid input"):
    DafnyCli.resolveBinary(None).flatMap:
      case Left(reason) => IO(assume(false, reason))
      case Right(binary) =>
        val log = Logger.fromFlags(verbose = false, quiet = true)
        DiscoverHints.run(List("fixtures/spec/url_shortener.spec"), Some(binary), 10, log)
          .assertEquals(ExitStatus.Violations)
