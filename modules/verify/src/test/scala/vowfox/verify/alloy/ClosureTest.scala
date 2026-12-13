package vowfox.verify.alloy

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.parser.testutil.SpecFixtures
import vowfox.verify.CheckOutcome
import vowfox.verify.Consistency
import vowfox.verify.VerificationConfig
import vowfox.verify.VerifierTool

import java.nio.file.Files
import java.nio.file.Path

class ClosureTest extends CatsEffectSuite:
  List(
    ("last", false, 4, CheckOutcome.Sat),
    ("first", false, 4, CheckOutcome.Unsat),
    ("first", true, 4, CheckOutcome.Sat),
    ("island", false, 4, CheckOutcome.Unsat),
    ("last", false, 3, CheckOutcome.Unsat)
  ).foreach: (destination, cycle, scope, expected) =>
    test(s"closure from first to $destination with cycle=$cycle at scope $scope"):
      for
        source <-
          IO.blocking(Files.readString(Path.of("docs/public/examples/library-transfers.spec")))
        graph =
          if cycle then source.replace("#routes[last] = 0", "routes[last] = {first}") else source
        ir <- SpecFixtures.buildFromSource(
                "closure",
                graph.replace("last in closure", s"$destination in closure")
              )
        report <-
          Consistency.runConsistencyChecks(ir, VerificationConfig.Default.copy(alloyScope = scope))
      yield
        val check = report.checks.find(_.id == "global").getOrElse(fail("missing global check"))
        assertEquals(check.tool, VerifierTool.Alloy)
        assertEquals(check.status, expected, check.detail.toString)

  test("invalid relation arguments produce a translator diagnostic"):
    val source = "service Bad { state { books: Set[Int] } invariant x: 1 in closure(books,1) }"
    for
      ir     <- SpecFixtures.buildFromSource("bad-closure", source)
      result <- Translator.translateGlobal(ir, 4)
    yield assert(result.left.exists(_.message.contains("closure")))

  test("closure resolves entity aliases and declares Bool when only relation endpoints need it"):
    val source = """service Connected {
                   |  entity Branch {}
                   |  type Depot = Branch
                   |  type Stop = Depot
                   |  state {
                   |    first: Stop
                   |    routes: Depot -> set Stop
                   |    enabled: Branch -> one Bool
                   |    preferred: Bool -> lone Branch
                   |  }
                   |  invariant loop: first in closure(routes,first)
                   |}""".stripMargin
    for
      ir     <- SpecFixtures.buildFromSource("aliases", source)
      report <- Consistency.runConsistencyChecks(ir, VerificationConfig.Default)
    yield
      val check = report.checks.find(_.id == "global").getOrElse(fail("missing global check"))
      assertEquals(check.tool, VerifierTool.Alloy)
      assertEquals(check.status, CheckOutcome.Sat, check.detail.toString)
