package vowfox.synth

import munit.CatsEffectSuite

class AssertionRepairTest extends CatsEffectSuite:
  private val loop = """var k := 0;
    |while k < n
    |  invariant 0 <= k <= n
    |{
    |  k := k + 1;
    |}
    |r := k;""".stripMargin

  private def propose(
      body: String,
      kind: String,
      clause: String,
      owner: String = "Count",
      reported: Option[String] = None
  ): Option[AssertionRepair.Proposal] =
    val source = "method Count(n: nat) returns (r: int)\n  ensures r == n\n{\n" +
      body.linesIterator.map("  " + _).mkString("\n") + "\n}\n"
    val line = source.linesIterator.indexWhere(_.trim == clause) + 1
    assert(line > 0)
    val error = VerifierError(
      kind,
      "diagnostic",
      line = Some(line),
      relatedClause = reported.orElse(Some(clause))
    )
    val record = IterationRecord(1, body, source, List(error), TokenUsage(0, 0), 0.0)
    val result = MockDafnyVerifier.run(List(MockDafnyVerifier.errors(owner, List(error))))
    AssertionRepair.propose("Count", body, record, result)

  List(("loop_invariant_failure", 9), ("loop_invariant_not_established", 5)).foreach:
    (kind, line) =>
      test(s"place $kind at the correct loop boundary"):
        val proposal = propose(loop, kind, "invariant 0 <= k <= n").getOrElse(fail("missing edit"))
        assertEquals(proposal.site.clauseLine, 6)
        assertEquals(proposal.site.insertionLine, line)
        assertEquals(proposal.site.operation, "Count")
        assertEquals(
          proposal.source.linesIterator.toList.lift(line - 1).map(_.trim),
          Some("assert 0 <= k <= n;")
        )
        assertEquals(
          proposal.body.linesIterator.filterNot(_.trim.startsWith("assert ")).mkString("\n"),
          loop
        )

  test("helper diagnostics, nested loops, ambiguous source and transfers fall back"):
    val category = "postcondition_violation"
    val clause   = "ensures r == n"
    assertEquals(propose("r := n;", category, clause, "Unrelated"), None)
    assertEquals(propose("r := n; return;", category, clause), None)
    assertEquals(
      propose(loop + "\n" + loop, "loop_invariant_failure", "invariant 0 <= k <= n"),
      None
    )
    assertEquals(propose("r := n;", category, clause, reported = Some("ensures false")), None)

  test("Dafny locates a failed loop step in a batch containing successful obligations"):
    DafnyCli.resolveBinary(None).flatMap:
      case Left(_) => cats.effect.IO(assume(false, "Dafny is unavailable"))
      case Right(binary) =>
        val body = loop.replace("k + 1", "k + 2")
        val source = "method Count(n: nat) returns (r: int)\n{\n" +
          body.linesIterator.map("  " + _).mkString("\n") + "\n}\n"
        DafnyCli.make(binary).use: verifier =>
          for
            first <- verifier.verify(source, 10)
            run    = first.fold(fail(_), identity)
            errors = run.implementationErrors(source, Set("Count"))
            record = IterationRecord(1, body, source, errors, TokenUsage(0, 0), 0.0)
            proposal =
              AssertionRepair.propose("Count", body, record, run).getOrElse(fail(run.rawStdout))
            checked <- verifier.verify(proposal.source, 10)
          yield
            assertEquals(proposal.site.insertionLine, 8)
            assert(
              checked.fold(fail(_), identity).implementationErrors(source, Set("Count")).nonEmpty
            )
