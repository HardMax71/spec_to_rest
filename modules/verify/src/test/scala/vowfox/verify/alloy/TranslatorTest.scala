package vowfox.verify.alloy

import munit.CatsEffectSuite
import vowfox.parser.testutil.SpecFixtures
import vowfox.verify.CheckStatus

class TranslatorTest extends CatsEffectSuite:

  test("powerset_demo translates to a valid Alloy module and solves sat"):
    for
      ir      <- SpecFixtures.loadIR("powerset_demo")
      moduleE <- Translator.translateGlobal(ir, scope = 5)
      module   = moduleE.toOption.get
      _        = assertEquals(module.name, "PowersetDemo")
      _ = assert(
            module.sigs.exists(_.name == "User"),
            s"missing User sig; got ${module.sigs.map(_.name)}"
          )
      _        = assert(module.sigs.exists(_.name == "State"), "missing State sig")
      _        = assertEquals(module.facts.size, 1)
      source   = Render.render(module)
      backend  = new AlloyBackend
      resultE <- backend.check(source, commandIdx = 0, timeoutMs = 30_000L)
      result   = resultE.toOption.get
    yield assertEquals(result.status, CheckStatus.Sat, s"expected sat; source=\n$source")

  test("Alloy render contains expected structural tokens"):
    for
      ir      <- SpecFixtures.loadIR("powerset_demo")
      moduleE <- Translator.translateGlobal(ir, scope = 5)
      module   = moduleE.toOption.get
      source   = Render.render(module)
    yield
      assert(source.contains("module PowersetDemo"), s"source=\n$source")
      assert(source.contains("sig User"), s"source=\n$source")
      assert(source.contains("one sig State"), s"source=\n$source")
      assert(source.contains("users: set User"), s"source=\n$source")
      assert(source.contains("fact someEmptySubsetExists"), s"source=\n$source")
      assert(source.contains("set User"), s"source=\n$source")
      assert(source.contains("run global"), s"source=\n$source")

  test("universal powerset — `all t in ^s | ...` surfaces as Left(AlloyTranslator)"):
    val spec =
      """service UnivDemo {
        |  entity User {
        |    id: Int
        |  }
        |  state { users: Set[User] }
        |  invariant everySubsetContainedInUsers:
        |    all t in ^users | t subset users
        |}""".stripMargin
    for
      ir      <- SpecFixtures.buildFromSource("UnivDemo", spec)
      moduleE <- Translator.translateGlobal(ir, scope = 5)
    yield
      val err = moduleE match
        case Left(e)  => e
        case Right(_) => fail("expected Left(AlloyTranslator)")
      assert(
        err.message.contains("higher-order") && err.message.contains("powerset"),
        s"expected higher-order/powerset error; got: ${err.message}"
      )

  test("standalone '^s' outside a binder surfaces as Left(AlloyTranslator)"):
    val spec =
      """service Bad {
        |  state { a: Set[Int] }
        |  invariant power:
        |    #(^a) >= 0
        |}""".stripMargin
    for
      ir      <- SpecFixtures.buildFromSource("Bad", spec)
      moduleE <- Translator.translateGlobal(ir, scope = 5)
    yield
      val err = moduleE match
        case Left(e)  => e
        case Right(_) => fail("expected Left(AlloyTranslator)")
      assert(
        err.message.contains("powerset") && err.message.contains("binder domain"),
        s"expected binder-domain error; got: ${err.message}"
      )

  test("a feasibility witness binds outputs as well as inputs"):
    val spec = """service Counter {
        |  state { n: Int }
        |  operation Read {
        |    input: x: Int
        |    output: answer: Int
        |    requires: x > 0
        |    ensures: answer = x
        |  }
        |}""".stripMargin
    for
      ir         <- SpecFixtures.buildFromSource("result", spec)
      op          = vowfox.ir.generated.VowfoxGenerated.svcOperations(ir).head
      translated <- Translator.translateOperationFeasibility(ir, op, scope = 4)
      source      = Render.render(translated.toOption.get)
      result     <- new AlloyBackend().check(source, commandIdx = 0, timeoutMs = 30_000L)
    yield
      assert(source.contains("Inputs.answer"), source)
      assertEquals(result.toOption.map(_.status), Some(CheckStatus.Sat), s"$result\n$source")

  test("an unused sequence output needs no Alloy field"):
    val spec = """service Library {
        |  operation Read {
        |    input: id: Int
        |    output: books: Seq[Int]
        |    requires: id > 0
        |    ensures: true
        |  }
        |}""".stripMargin
    for
      ir         <- SpecFixtures.buildFromSource("unused", spec)
      op          = vowfox.ir.generated.VowfoxGenerated.svcOperations(ir).head
      translated <- Translator.translateOperationFeasibility(ir, op, scope = 4)
    yield assert(translated.exists(m => !Render.render(m).contains("books")), translated.toString)

  test("Alloy rejects an output shadowing an input"):
    val spec = """service Library {
        |  operation Read {
        |    input: id: Int
        |    output: id: Int
        |    requires: id > 0
        |    ensures: id = 1
        |  }
        |}""".stripMargin
    for
      ir         <- SpecFixtures.buildFromSource("alias", spec)
      op          = vowfox.ir.generated.VowfoxGenerated.svcOperations(ir).head
      translated <- Translator.translateOperationFeasibility(ir, op, scope = 4)
    yield assert(
      translated.left.exists(_.message.contains("both an input and an output")),
      translated.toString
    )

  test("an unused entity output still requires a witness"):
    val spec = """service Library {
        |  entity Book { id: Int }
        |  operation Read {
        |    input: id: Int
        |    output: book: Book
        |    requires: id > 0
        |    ensures: true
        |  }
        |}""".stripMargin
    for
      ir         <- SpecFixtures.buildFromSource("unused-entity", spec)
      op          = vowfox.ir.generated.VowfoxGenerated.svcOperations(ir).head
      translated <- Translator.translateOperationFeasibility(ir, op, scope = 4)
      source      = Render.render(translated.toOption.get)
    yield assert(source.contains("book: one Book"), source)
