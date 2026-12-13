package vowfox.testgen

import cats.effect.IO
import vowfox.ir.generated.VowfoxGenerated.BoolLitF
import vowfox.ir.generated.VowfoxGenerated.IdentifierF
import vowfox.ir.generated.VowfoxGenerated.InvariantDeclFull
import vowfox.ir.generated.VowfoxGenerated.ServiceIRFull
import vowfox.ir.generated.VowfoxGenerated.SetComprehensionF
import vowfox.parser.testutil.SpecFixtures
import vowfox.profile.Annotate
import vowfox.profile.ProfiledService

// Emission/translation unit tests exercise logic that only applies to *implemented*
// operations. The orthogonal "skip fail-loud stubs" gate (StubOps / Finding 1) is
// covered by its own focused tests; everywhere else, ops that would otherwise be
// fail-loud stubs are marked synthesized so Finding 1 is transparent and the logic
// under test actually runs.
object SynthFixture:

  private val defaultTarget = "python-fastapi-postgres"

  def load(
      name: String,
      target: String = defaultTarget,
      directory: String = "spec"
  ): IO[ProfiledService] =
    SpecFixtures.loadIR(name, directory).map(profiled(_, target))

  def raw(name: String): IO[ProfiledService] =
    SpecFixtures.loadIR(name).map(Annotate.buildProfiledService(_, defaultTarget))

  def fromSource(spec: String, label: String = "spec"): IO[ProfiledService] =
    SpecFixtures.buildFromSource(label, spec).map(profiled(_))

  def asSynthesized(profiled: ProfiledService): ProfiledService =
    Annotate.attachDafnyMethods(
      profiled,
      profiled.operations
        .filter(op => StubOps.isStub(profiled, op))
        .map(op => op.operationName -> s"_dafny_kernel.${op.operationName}")
        .toMap
    )

  def profiled(ir: ServiceIRFull, target: String = defaultTarget): ProfiledService =
    asSynthesized(Annotate.buildProfiledService(ir, target))

  val invalidInvariant: ServiceIRFull =
    ServiceIRFull(
      a = "X",
      b = Nil,
      c = Nil,
      d = Nil,
      e = Nil,
      f = None,
      g = Nil,
      h = Nil,
      i = List(
        InvariantDeclFull(
          Some("badInv"),
          SetComprehensionF(
            "x",
            IdentifierF("nonsense", None),
            BoolLitF(true, None),
            None
          ),
          None
        )
      ),
      j = Nil,
      k = Nil,
      l = Nil,
      m = Nil,
      n = None,
      o = Nil,
      p = None
    )
