package vowfox.verify.z3

import cats.effect.IO
import cats.effect.Resource
import munit.CatsEffectSuite
import vowfox.parser.testutil.SpecFixtures
import vowfox.verify.CheckStatus
import vowfox.verify.VerificationConfig

class BackendTest extends CatsEffectSuite:

  private val wasmBackend: Resource[IO, WasmBackend] = WasmBackend.make

  private def emptyArtifact: TranslatorArtifact =
    TranslatorArtifact(Nil, Nil, Nil, Nil, Nil, hasPostState = false)

  private def intSet: Z3Sort =
    Z3Sort.SetOf(Z3Sort.Int)

  private val declareX = Z3FunctionDecl("x", Nil, Z3Sort.Int)
  private val setA     = Z3Expr.App("A", Nil)
  private val setB     = Z3Expr.App("B", Nil)
  private val x        = Z3Expr.App("x", Nil)
  private val inA      = Z3Expr.SetMember(x, setA)
  private val inB      = Z3Expr.SetMember(x, setB)

  private def runScript(script: Z3Script): IO[SmokeCheckResult] =
    wasmBackend.use: backend =>
      backend.check(script, VerificationConfig.Default).map(_.toOption.get)

  private def runIR(name: String): IO[SmokeCheckResult] =
    for
      ir      <- SpecFixtures.loadIR(name)
      scriptE <- Translator.translate(ir)
      script   = scriptE.toOption.get
      result  <- runScript(script)
    yield result

  test("trivial empty script is sat"):
    runScript(Z3Script(Nil, Nil, Nil, emptyArtifact)).map: result =>
      assertEquals(result.status, CheckStatus.Sat)

  test("assertion (false) is unsat"):
    runScript(Z3Script(Nil, Nil, List(Z3Expr.BoolLit(false)), emptyArtifact)).map: result =>
      assertEquals(result.status, CheckStatus.Unsat)

  test("simple integer assertion (>= 0) is sat"):
    val script = Z3Script(
      sorts = Nil,
      funcs = List(Z3FunctionDecl("x", Nil, Z3Sort.Int)),
      assertions = List(
        Z3Expr.Cmp(CmpOp.Ge, Z3Expr.App("x", Nil), Z3Expr.IntLit(BigInt(0)))
      ),
      artifact = emptyArtifact
    )
    runScript(script).map(r => assertEquals(r.status, CheckStatus.Sat))

  test("contradictory ints are unsat"):
    val script = Z3Script(
      sorts = Nil,
      funcs = List(Z3FunctionDecl("x", Nil, Z3Sort.Int)),
      assertions = List(
        Z3Expr.Cmp(CmpOp.Ge, Z3Expr.App("x", Nil), Z3Expr.IntLit(BigInt(10))),
        Z3Expr.Cmp(CmpOp.Le, Z3Expr.App("x", Nil), Z3Expr.IntLit(BigInt(5)))
      ),
      artifact = emptyArtifact
    )
    runScript(script).map(r => assertEquals(r.status, CheckStatus.Unsat))

  test("url_shortener invariants are sat"):
    runIR("url_shortener").map(r => assertEquals(r.status, CheckStatus.Sat))

  test("unsat_invariants fixture is unsat"):
    runIR("unsat_invariants").map(r => assertEquals(r.status, CheckStatus.Unsat))

  test("safe_counter invariants are sat"):
    runIR("safe_counter").map(r => assertEquals(r.status, CheckStatus.Sat))

  List((3, CheckStatus.Sat), (4, CheckStatus.Unsat)).foreach: (value, expected) =>
    test(
      s"membership in set literal: x = $value ∧ x ∈ {1,2,3} is ${expected.toString.toLowerCase}"
    ):
      val elements = List(1, 2, 3).map(n => Z3Expr.IntLit(BigInt(n)))
      val assertions = List(
        Z3Expr.Cmp(CmpOp.Eq, x, Z3Expr.IntLit(BigInt(value))),
        Z3Expr.SetMember(x, Z3Expr.SetLit(Z3Sort.Int, elements))
      )
      runScript(Z3Script(Nil, List(declareX), assertions, emptyArtifact))
        .map(r => assertEquals(r.status, expected))

  test("empty set membership is unsat"):
    val script = Z3Script(
      sorts = Nil,
      funcs = List(Z3FunctionDecl("x", Nil, Z3Sort.Int)),
      assertions = List(
        Z3Expr.SetMember(Z3Expr.App("x", Nil), Z3Expr.EmptySet(Z3Sort.Int))
      ),
      artifact = emptyArtifact
    )
    runScript(script).map(r => assertEquals(r.status, CheckStatus.Unsat))

  private def inResult(op: SetOpKind): Z3Expr =
    Z3Expr.SetMember(x, Z3Expr.SetBinOp(op, setA, setB))

  List(
    "set union membership: x ∈ A ∧ ¬(x ∈ A ∪ B) is unsat" -> List(
      inA,
      Z3Expr.Not(inResult(SetOpKind.Union))
    ),
    "set intersection — forward: x ∈ A ∩ B ∧ ¬(x ∈ A ∧ x ∈ B) is unsat" -> List(
      inResult(SetOpKind.Intersect),
      Z3Expr.Not(Z3Expr.And(List(inA, inB)))
    ),
    "set intersection — converse: x ∈ A ∧ x ∈ B ∧ ¬(x ∈ A ∩ B) is unsat" -> List(
      inA,
      inB,
      Z3Expr.Not(inResult(SetOpKind.Intersect))
    ),
    "set difference: x ∈ A \\ B ∧ x ∈ B is unsat" -> List(inResult(SetOpKind.Diff), inB),
    "set subset: A ⊆ B ∧ x ∈ A ∧ ¬(x ∈ B) is unsat" -> List(
      Z3Expr.SetBinOp(SetOpKind.Subset, setA, setB),
      inA,
      Z3Expr.Not(inB)
    )
  ).foreach: (name, assertions) =>
    test(name):
      val declarations =
        List(declareX, Z3FunctionDecl("A", Nil, intSet), Z3FunctionDecl("B", Nil, intSet))
      runScript(Z3Script(Nil, declarations, assertions, emptyArtifact))
        .map(r => assertEquals(r.status, CheckStatus.Unsat))

  test("set_ops fixture invariants are sat at the IR level"):
    runIR("set_ops").map(r => assertEquals(r.status, CheckStatus.Sat))

  List(
    ("true guard selects then-branch", Z3Expr.BoolLit(true), BigInt(5), CheckStatus.Sat),
    ("false guard selects else-branch", Z3Expr.BoolLit(false), BigInt(3), CheckStatus.Sat),
    ("true guard does not select else-branch", Z3Expr.BoolLit(true), BigInt(3), CheckStatus.Unsat)
  ).foreach: (name, guard, equalsTo, expected) =>
    test(s"ite renders and solves: $name"):
      val ite = Z3Expr.Ite(guard, Z3Expr.IntLit(BigInt(5)), Z3Expr.IntLit(BigInt(3)))
      val script = Z3Script(
        sorts = Nil,
        funcs = Nil,
        assertions = List(Z3Expr.Cmp(CmpOp.Eq, ite, Z3Expr.IntLit(equalsTo))),
        artifact = emptyArtifact
      )
      runScript(script).map(r => assertEquals(r.status, expected))

  private def optInt: Z3Sort =
    Z3Sort.OptionOf(Z3Sort.Int)

  List(
    (
      "some(5) is distinct from none (sat)",
      List(
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), Z3Expr.OptSome(Z3Expr.IntLit(BigInt(5)))),
        Z3Expr.Not(Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), Z3Expr.OptNone(Z3Sort.Int)))
      ),
      CheckStatus.Sat
    ),
    (
      "x = none and x = some(5) is unsat",
      List(
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), Z3Expr.OptNone(Z3Sort.Int)),
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), Z3Expr.OptSome(Z3Expr.IntLit(BigInt(5))))
      ),
      CheckStatus.Unsat
    )
  ).foreach: (name, assertions, expected) =>
    test(s"option datatype renders and solves: $name"):
      val script = Z3Script(
        sorts = Nil,
        funcs = List(Z3FunctionDecl("x", Nil, optInt)),
        assertions = assertions,
        artifact = emptyArtifact
      )
      runScript(script).map(r => assertEquals(r.status, expected))

  List(
    (
      "x = \"a\" and x = \"b\" is unsat (distinct literals)",
      List(
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), Z3Expr.StrLit("a")),
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), Z3Expr.StrLit("b"))
      ),
      CheckStatus.Unsat
    ),
    (
      "x = \"a\" and x != \"b\" is sat",
      List(
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), Z3Expr.StrLit("a")),
        Z3Expr.Not(Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), Z3Expr.StrLit("b")))
      ),
      CheckStatus.Sat
    )
  ).foreach: (name, assertions, expected) =>
    test(s"string theory renders and solves: $name"):
      val script = Z3Script(
        sorts = Nil,
        funcs = List(Z3FunctionDecl("x", Nil, Z3Sort.Str)),
        assertions = assertions,
        artifact = emptyArtifact
      )
      runScript(script).map(r => assertEquals(r.status, expected))

  private def seqLit(xs: Int*): Z3Expr =
    Z3Expr.SeqLit(Z3Sort.Int, xs.toList.map(i => Z3Expr.IntLit(BigInt(i))))

  List(
    (
      "x = [1,2] and x = [1,2] is sat",
      List(
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), seqLit(1, 2)),
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), seqLit(1, 2))
      ),
      CheckStatus.Sat
    ),
    (
      "x = [1] and x = [2] is unsat (distinct sequences)",
      List(
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), seqLit(1)),
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("x", Nil), seqLit(2))
      ),
      CheckStatus.Unsat
    )
  ).foreach: (name, assertions, expected) =>
    test(s"seq theory renders and solves: $name"):
      val script = Z3Script(
        sorts = Nil,
        funcs = List(Z3FunctionDecl("x", Nil, Z3Sort.SeqOf(Z3Sort.Int))),
        assertions = assertions,
        artifact = emptyArtifact
      )
      runScript(script).map(r => assertEquals(r.status, expected))

  private def mapLit(kvs: (Int, Int)*): Z3Expr =
    Z3Expr.MapLit(
      Z3Sort.Int,
      Z3Sort.Int,
      kvs.toList.map { case (k, v) => (Z3Expr.IntLit(BigInt(k)), Z3Expr.IntLit(BigInt(v))) }
    )

  List(
    (
      "m = {1->10,2->20} twice is sat",
      List(
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("m", Nil), mapLit(1 -> 10, 2 -> 20)),
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("m", Nil), mapLit(1 -> 10, 2 -> 20))
      ),
      CheckStatus.Sat
    ),
    (
      "m = {1->10} and m = {2->20} is unsat (distinct maps)",
      List(
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("m", Nil), mapLit(1 -> 10)),
        Z3Expr.Cmp(CmpOp.Eq, Z3Expr.App("m", Nil), mapLit(2 -> 20))
      ),
      CheckStatus.Unsat
    )
  ).foreach: (name, assertions, expected) =>
    test(s"map theory renders and solves: $name"):
      val script = Z3Script(
        sorts = Nil,
        funcs = List(Z3FunctionDecl("m", Nil, Z3Sort.MapOf(Z3Sort.Int, Z3Sort.Int))),
        assertions = assertions,
        artifact = emptyArtifact
      )
      runScript(script).map(r => assertEquals(r.status, expected))
