package vowfox.lint

import munit.CatsEffectSuite
import vowfox.ir.generated.VowfoxGenerated.SpanT
import vowfox.lint.testutil.SpecFixtures

class ContractTypesTest extends CatsEffectSuite:
  private val library =
    """type CopyId = Id
      |type Id = Int where value > 0
      |enum Status { OPEN, CLOSED }
      |entity Loan { id: CopyId status: Status }
      |state {
      |  loans: CopyId -> lone Loan
      |  home: CopyId -> one String
      |  staff: CopyId -> some String
      |  subjects: CopyId -> set String
      |  index: Map[String, Seq[CopyId]]
      |  reader: Option[CopyId]
      |}
      |predicate positive(n: Int) = n > 0
      |function twice(n: Int): Int = n * 2
      |""".stripMargin

  test("invalid parameter comparison and result both point to the source expressions"):
    SpecFixtures.loadLintIR("l01_invalid_contract").map: ir =>
      val errors = Lint.run(ir)
      assertEquals(errors.map(_.code), List("L01", "L01"))
      assertEquals(
        errors.flatMap(_.span.collect { case SpanT(line, col, _, _) =>
          line.toInt -> col.toInt
        }),
        List((5, 14), (6, 13))
      )
      assert(errors.head.message.contains("String and Int"))
      assert(errors.last.message.contains("Bool and Int"))

  List(
    ("entity Book { self: Int where value > 0 }", "'self' is reserved"),
    ("function bad(): Int = 0.7", "expects Int"),
    ("function bad(): Seq[Int] = [1, 0.5]", "expects Seq[Int]"),
    ("type Missing = Seq[Unknown]", "unknown type 'Unknown'"),
    ("type First = Option[Second] type Second = First", "cyclic type alias"),
    ("type Count = Int where value + 1", "type refinement"),
    ("entity Book { title: String where len(value) }", "field refinement"),
    ("entity Book { id: Int invariant: self.id }", "entity invariant"),
    ("predicate bad(x: Int) = twice(x)", "result of 'bad'"),
    ("function bad(): String = positive(2)", "result of 'bad'"),
    ("fact bad: twice(1)", "fact expects Bool"),
    ("invariant bad: #loans", "invariant expects Bool"),
    ("temporal bad: always(#loans)", "temporal condition"),
    ("operation Get { requires: #loans }", "requires expects Bool"),
    ("operation Get { ensures: 1 }", "ensures expects Bool"),
    ("operation Get { output: ok: Bool requires: ok ensures: ok }", "output 'ok'"),
    ("operation Get { requires: loans' = loans }", "prime"),
    ("operation Get { ensures: pre(loans') = loans }", "nest"),
    ("operation Get { output: key: Int ensures: pre(loans[key]) = loans[1] }", "output 'key'"),
    ("operation Get { requires: reader != none ensures: reader' > 0 }", "Option[Int]"),
    ("invariant bad: pre(index) = index", "pre"),
    ("operation Get { input: x: Int ensures: pre(x) = x }", "state field"),
    ("operation Get { output: ok: Bool ensures: ok' }", "state field"),
    ("operation Get { ensures: let loans = true in loans' }", "state field"),
    (
      """operation Get { input: id: Int ensures: true }
      |transition Change { entity: Loan field: status OPEN -> CLOSED via Get when self.id + id }""".stripMargin,
      "transition guard"
    )
  ).foreach: (source, message) =>
    test(s"reject invalid declaration or condition in $source"):
      invalid(source, message)

  private def invalid(source: String, message: String) =
    SpecFixtures.buildFromSource("invalid", s"service Library { $library $source }").map: ir =>
      val errors = Lint.run(ir).filter(_.level == LintLevel.Error)
      assertEquals(errors.length, 1, errors)
      val error = errors.head
      assertEquals(error.code, "L01", errors)
      assert(error.span.nonEmpty, errors)
      assert(error.message.contains(message), errors)

  List(
    ("positive(1.5)", "expects Int"),
    ("all i: Int | i", "quantifier body"),
    ("positive(true)", "argument 'n'"),
    ("twice(1, 2) = 2", "expects 1"),
    ("now(1) = now()", "expects 0"),
    ("len(1) = 1", "len"),
    ("abs(home[1]) = 1", "abs"),
    ("sum(index[\"a\"], x => positive(x)) > 0", "numeric results"),
    ("all k in loans | loans[k].unknown = 1", "no field"),
    ("all k in loans | loans[k].id", "quantifier body"),
    ("all k in loans | k = false", "Int and Bool"),
    ("some k: Loan | k.status = Status.MISSING", "enum variant"),
    ("all k in 5 | k = k", "collection"),
    ("let x = true in twice(x) > 0", "argument"),
    ("(if 1 then true else false)", "if condition"),
    ("(if true then 1 else false) = 1", "branches"),
    ("1 in {k in loans | k + 1}", "set filter"),
    ("#(loans + {1 -> false}) > 0", "Map"),
    ("#(loans - {true}) > 0", "Map"),
    ("loans[false].id = 1", "map key"),
    ("index[\"a\"][false] = 1", "sequence index"),
    ("#subjects[1] = #home[1] and staff[1] = home[1]", "Set[String] and String"),
    ("reader = some(false)", "Option[Bool]"),
    ("reader + 1 > 0", "Option[Int]"),
    ("reader != none and (let reader = some(2) in reader > 0)", "Option[Int]"),
    ("home[1] = none", "Option"),
    ("[{1}, {false}] = []", "collection"),
    ("#{1 -> true, 2 -> 0} > 0", "collection"),
    ("Loan { id = true, status = OPEN }.id = 1", "field 'id'"),
    ("Loan { id = 1 }.id = 1", "missing status"),
    ("Loan { id = 1, id = 2, status = OPEN }.id = 1", "duplicate assignment"),
    ("(loans[1] with { id = 2, id = 3 }).id = 3", "duplicate assignment"),
    ("(loans[1] with { status = 1 }).id = 1", "field 'status'"),
    ("now() + now() = now()", "DateTime"),
    ("#(^index) > 0", "Map")
  ).foreach: (expr, message) =>
    test(s"type error in $expr"):
      invalid(s"fact bad: $expr", message)

  test("primitive domains and mixed numeric branches, arguments and collections"):
    val source =
      """service Fees {
        |  function amount(x: Float): Float = x
        |  function fee(free: Bool): Float = if free then 0 else 0.5
        |  function fees(): Seq[Float] = [0.5, 1, amount(2)]
        |  fact valid: all i: Int, b: Boolean | b implies i + fee(b) >= i
        |}""".stripMargin
    SpecFixtures.buildFromSource("fees", source).map: ir =>
      assertEquals(Lint.run(ir), Nil)

  test("resolve aliases, dependent binders, field updates and collection types"):
    val source =
      s"""service Library {
         |  $library
         |  invariant ids: all key in index, id in index[key] | positive(id)
         |  invariant allLoans: all item: Loan | item.status = Status.OPEN or item.status = CLOSED
         |  invariant hasHome: all id in loans | home[id] in staff[id] union subjects[id]
         |  fact totals: sum(dom(loans), twice) >= sum(ran(loans), loan => loan.id)
         |  operation Close {
         |    input: id: Int
         |    output: result: Option[Loan]
         |    requires: reader != none
         |              positive(reader)
         |    ensures: result = (if id in loans then some(loans[id] with { status = CLOSED }) else none)
         |             pre(loans[id].id) = id
         |             loans' = pre(loans) - {id}
         |  }
         |}""".stripMargin
    SpecFixtures.buildFromSource("library", source).map: ir =>
      assertEquals(Lint.run(ir).filter(_.level == LintLevel.Error), Nil)
