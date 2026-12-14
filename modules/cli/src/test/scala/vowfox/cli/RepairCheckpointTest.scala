package vowfox.cli

import cats.effect.IO
import cats.effect.Resource
import io.circe.parser
import munit.CatsEffectSuite
import vowfox.synth.CegisBudget
import vowfox.synth.IterationRecord
import vowfox.synth.PromptStrategy
import vowfox.synth.TokenUsage
import vowfox.synth.VerifierError

import java.nio.file.Files
import java.nio.file.Path

class RepairCheckpointTest extends CatsEffectSuite:

  private val budget =
    CegisBudget(maxIterations = 4, maxInputTokens = 500, maxOutputTokens = 300, maxCostUsd = 0.1)
  private val options = SynthVerifyOptions(
    "Reserve",
    "model",
    0.0,
    100,
    true,
    None,
    None,
    30,
    4,
    0.1,
    300
  )
  private val failed = IterationRecord(
    1,
    "private fragment",
    "method Reserve() { assert false; }",
    List(VerifierError("assertion", "failed assertion", Some(1), Some(20), Some("assert false"))),
    TokenUsage(40, 22),
    0.03
  )

  private def folder: Resource[IO, Path] =
    Resource.make(IO.blocking(Files.createTempDirectory("vowfox-checkpoint"))): root =>
      IO.blocking:
        val paths = Files.walk(root)
        try paths.sorted(java.util.Comparator.reverseOrder()).forEach: file =>
            val _ = Files.deleteIfExists(file)
        finally paths.close()

  private def write(root: Path, record: IterationRecord): IO[Path] =
    RepairCheckpoint.prepare(Some(root.toString)).flatMap:
      case None => IO(fail("checkpoint was not enabled"))
      case Some(dir) =>
        val first = RepairCheckpoint.First("model", PromptStrategy.ZeroShot, record)
        RepairCheckpoint.write(dir, options, budget, Some(first)).as(dir)

  test("the rejected file and first diagnostic preserve an exact, matched budget"):
    folder.use: root =>
      write(root, failed).flatMap: dir =>
        IO.blocking:
          assertEquals(Files.readString(dir.resolve("failed.dfy")), failed.fullCandidate)
          val json = Files.readString(dir.resolve("checkpoint.json"))
          assert(!json.contains("private fragment"))
          val cursor    = parser.parse(json).fold(e => fail(e.message), _.hcursor)
          val first     = cursor.downField("firstFailure")
          val remaining = first.downField("remaining")
          assertEquals(remaining.get[Int]("iterations").toOption, Some(3))
          assertEquals(remaining.get[Int]("inputTokens").toOption, Some(460))
          assertEquals(remaining.get[Int]("outputTokens").toOption, Some(278))
          assertEquals(remaining.get[BigDecimal]("costUsd").toOption, Some(BigDecimal("0.07")))
          assertEquals(
            first.downField("diagnostics").downArray.get[Int]("column").toOption,
            Some(20)
          )

  List(
    "cache"                 -> failed.copy(iteration = 0),
    "timeout"               -> failed.copy(errors = List(VerifierError("timeout", "TimedOut"))),
    "malformed"             -> failed.copy(fullCandidate = ""),
    "no_verifier_rejection" -> failed.copy(errors = Nil),
    "not_initial"           -> failed.copy(iteration = 2)
  ).foreach: (reason, record) =>
    test(s"exclude $reason without storing source or overwriting another capture"):
      folder.use: root =>
        for
          previous <- write(root, failed)
          dir      <- write(root, record)
          _ <- IO.blocking:
                 assert(!Files.exists(dir.resolve("failed.dfy")))
                 assert(Files.readString(dir.resolve("checkpoint.json")).contains(reason))
                 assertEquals(
                   Files.readString(previous.resolve("failed.dfy")),
                   failed.fullCandidate
                 )
        yield ()

  test("a run without capture does not allocate any output"):
    RepairCheckpoint.prepare(None).map(dir => assert(dir.isEmpty))
