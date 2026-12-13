package vowfox.codegen

import munit.CatsEffectSuite
import vowfox.codegen.openapi.OpenApi
import vowfox.codegen.testutil.SpecFixtures
import vowfox.profile.Annotate

class RefinementEmissionTest extends CatsEffectSuite:
  private val library =
    """service Library {
      |  type Positive = Int where value > 0
      |  type Days = Positive where value <= 30
      |  type Code = String where len(value) >= 2 and value matches /[A-Z]+/
      |  entity Loan {
      |    id: Int
      |    days: Days
      |    extension: Option[Days]
      |    code: Option[Code]
      |    title: String where len(value) >= 1 and len(value) <= 3
      |  }
      |  state { loans: Int -> lone Loan }
      |  operation CreateLoan {
      |    input: days: Days, extension: Option[Days], code: Option[Code], title: String
      |    output: loan: Loan
      |    ensures: loan.days = days
      |             loan.extension = extension
      |             loan.code = code
      |             loan.title = title
      |             loans' = pre(loans) + {loan.id -> loan}
      |  }
      |}""".stripMargin

  private val targets = List(
    ("go-chi", "internal/models/loan.go", "migrations/001_initial_schema.up.sql"),
    ("ts-express", "src/schemas/loan.ts", "prisma/migrations/001_initial_schema/migration.sql"),
    ("python-fastapi", "app/schemas/loan.py", "alembic/versions/001_initial_schema.py")
  )

  for
    (framework, validator, migration) <- targets
    database                          <- List("sqlite", "mysql", "postgres")
  do
    test(s"$framework-$database keeps optional and inherited bounds in request, API and migration"):
      SpecFixtures.buildFromSource("day-bounds", library).map: ir =>
        val profiled = Annotate.buildProfiledService(ir, s"$framework-$database")
        val files    = Emit.emitProject(profiled).map(f => f.path -> f.content).toMap
        val schemas  = OpenApi.buildOpenApiDocument(profiled).components.schemas
        List("LoanCreate", "LoanRead", "LoanUpdate").foreach: model =>
          val fields    = schemas(model).properties.getOrElse(fail(s"$model properties missing"))
          val extension = fields("extension")
          assertEquals(extension.maximum, Some(30.0))
          assertEquals(extension.exclusiveMinimum, Some(0.0))
          assert(extension.`type`.exists(_.contains("null")))
          assertEquals(fields("code").pattern, Some("^(?:[A-Z]+)$"))
        val schema = files(validator)
        val checks = framework match
          case "go-chi" => List(
              "if b.Extension != nil",
              "*b.Extension > 30",
              "*b.Extension <= 0",
              "RuneCountInString(*b.Code)"
            )
          case "ts-express" =>
            List(".int().lte(30).gt(0).nullable().default(null)", "Array.from(s).length >= 2")
          case _ => List("extension: int | None = Field(default=None, le=30, gt=0)", "min_length=2")
        checks.foreach(token => assert(schema.contains(token), schema))
        val ddl = files(migration)
        List("days > 0", "days <= 30", "extension > 0", "extension <= 30", "length(code) >= 2")
          .foreach(rule => assert(ddl.contains(rule), ddl))
        val warnings = RefinementDiagnostics.warnings(profiled)
        assertEquals(
          warnings.exists(_.contains("Loan.code needs a regex check")),
          database == "sqlite"
        )
        assertEquals(ddl.contains("[A-Z]+"), database != "sqlite")

  test("unsupported field rules, path parameters and refined results name remaining obligations"):
    val source =
      """service Shelf {
        |  type Small = Int where value > 0
        |  entity Book { id: Int title: String where len(value) != 4 }
        |  operation GetBook { input: id: Small output: copies: Small }
        |}""".stripMargin
    SpecFixtures.buildFromSource("gaps", source).map: ir =>
      val profile  = Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      val warnings = RefinementDiagnostics.warnings(profile)
      List("Book.title", "GetBook.id", "GetBook.copies").foreach: name =>
        assert(warnings.exists(_.contains(name)), warnings.mkString("\n"))

  test("a second pattern adds a separate Pydantic validator and a schema warning"):
    val source =
      library.replace("code: Option[Code]\n", "code: Option[Code] where value matches /A.*/\n")
    SpecFixtures.buildFromSource("two-patterns", source).map: ir =>
      val profile = Annotate.buildProfiledService(ir, "python-fastapi-sqlite")
      val files   = Emit.emitProject(profile).map(f => f.path -> f.content).toMap
      val schema  = files("app/schemas/loan.py")
      assert(schema.contains("AfterValidator(TypeAdapter("), schema)
      assert(schema.contains("^(?:A.*)$") && schema.contains("^(?:[A-Z]+)$"), schema)
      assert(RefinementDiagnostics.warnings(profile).exists(_.contains("several patterns")))
