package vowfox.codegen

import cats.effect.IO
import munit.CatsEffectSuite
import vowfox.codegen.migration.SchemaDiff
import vowfox.codegen.testutil.SpecFixtures
import vowfox.convention.RelationStorage
import vowfox.convention.Schema
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.Annotate

import java.sql.DriverManager
import java.sql.SQLException
import java.sql.Statement
import scala.util.Using

class RelationStorageTest extends CatsEffectSuite:

  private def service(mult: String) =
    val spec = s"""service Library {
                  |  entity Reader { id: Int }
                  |  entity Book { id: Int }
                  |  state { picks: Reader -> $mult Book }
                  |}""".stripMargin
    SpecFixtures.buildFromSource("library", spec)

  private def generated(ir: ServiceIRFull, target: String): Map[String, String] =
    Emit.emitProject(Annotate.buildProfiledService(ir, target)).map(f => f.path -> f.content).toMap

  private def rejected(stmt: Statement, sql: String): Unit =
    val failure = intercept[SQLException](stmt.executeUpdate(sql))
    assert(failure.getMessage.contains("CONSTRAINT"), failure.getMessage)

  private def exercise(
      stmt: Statement,
      required: Boolean,
      many: Boolean,
      audit: Option[String]
  ): Unit =
    def missing: Boolean =
      audit.exists(query => Using.resource(stmt.executeQuery(query))(_.next()))
    stmt.executeUpdate("INSERT INTO readers(id) VALUES (1),(2)")
    stmt.executeUpdate("INSERT INTO books(id) VALUES (10),(20),(30)")
    assertEquals(missing, required)
    rejected(stmt, "INSERT INTO rel_picks(source_id,target_id) VALUES (9,10)")
    stmt.executeUpdate("INSERT INTO rel_picks(source_id,target_id) VALUES (1,10),(2,10)")
    assert(!missing)
    rejected(stmt, "INSERT INTO rel_picks(source_id,target_id) VALUES (1,10)")
    val second = "INSERT INTO rel_picks(source_id,target_id) VALUES (1,20)"
    if many then
      stmt.executeUpdate(second)
      stmt.executeUpdate("DELETE FROM rel_picks WHERE target_id=20")
      assert(!missing)
    else rejected(stmt, second)
    rejected(stmt, "UPDATE rel_picks SET target_id=999 WHERE source_id=1")
    stmt.executeUpdate("UPDATE rel_picks SET target_id=30 WHERE source_id=1")
    if required then rejected(stmt, "DELETE FROM books WHERE id=30")
    else
      stmt.executeUpdate("DELETE FROM books WHERE id=30")
      assertEquals(stmt.executeUpdate("DELETE FROM rel_picks WHERE source_id=1"), 0)
    val db     = stmt.getConnection
    val before = db.setSavepoint()
    stmt.executeUpdate("DELETE FROM rel_picks WHERE source_id=2")
    assertEquals(missing, required)
    db.rollback(before)
    assert(!missing)
    stmt.executeUpdate("DELETE FROM readers WHERE id=2")
    assertEquals(stmt.executeUpdate("DELETE FROM rel_picks WHERE source_id=2"), 0)
    assert(!missing)

  List(("one", true, false), ("lone", false, false), ("some", true, true), ("set", false, true)).foreach:
    (mult, required, many) =>
      test(s"$mult checks inserts, updates, target deletes and unlinking in SQLite"):
        service(mult).flatMap: ir =>
          IO.blocking:
            List(
              "go-chi"     -> "migrations/001_initial_schema.up.sql",
              "ts-express" -> "prisma/migrations/001_initial_schema/migration.sql"
            ).foreach: (target, path) =>
              val files = generated(ir, s"$target-sqlite")
              Using.resource(DriverManager.getConnection("jdbc:sqlite::memory:")): db =>
                Using.resource(db.createStatement()): stmt =>
                  stmt.execute("PRAGMA foreign_keys=ON")
                  db.setAutoCommit(false)
                  files(path).split(";").map(_.trim).filter(_.nonEmpty).foreach(s =>
                    stmt.execute(s)
                  )
                  exercise(stmt, required, many, files.get(RelationStorage.checksPath))

      test(s"$mult uses the source key and target deletion policy on every dialect"):
        service(mult).map: ir =>
          for
            lang <- List("go-chi", "ts-express", "python-fastapi")
            db   <- List("sqlite", "postgres", "mysql")
          do
            val files = generated(ir, s"$lang-$db")
            val migration = files.find((path, _) =>
              path.contains("001_initial_schema") && !path.contains("down")
            ).getOrElse(fail(files.keys.mkString(",")))._2
            val policy     = if required then "RESTRICT" else "CASCADE"
            val keys       = if many then "(source_id, target_id)" else "(source_id)"
            val normalized = migration.replace("\"", "").replace("[", "(").replace("]", ")")
            val membership = normalized.linesIterator.find(_.contains("idx_rel_picks_membership"))
            val foreignKey = normalized.linesIterator.find(_.contains("fk_rel_picks_target_id"))
            assert(
              membership.exists(line =>
                line.contains(keys) &&
                  (line.contains("UNIQUE INDEX") || line.contains("unique=True"))
              ),
              migration
            )
            assert(
              foreignKey.exists(line =>
                line.contains("target_id") &&
                  (line.contains(s"ON DELETE $policy") || line.contains(s"ondelete=$policy"))
              ),
              migration
            )
            assertEquals(files.contains(RelationStorage.checksPath), required)

  test("narrowing set to one replaces the unique key and foreign key without dropping data"):
    for
      prev <- service("set")
      next <- service("one")
    yield
      val ops = SchemaDiff.compute(Schema.deriveSchema(prev), Schema.deriveSchema(next))
      assertEquals(SchemaDiff.destructive(ops).size, 0)
      val keys     = ops.collect { case AddIndex("rel_picks", ix) => indexColumns(ix) }
      val policies = ops.collect { case AddForeignKey("rel_picks", fk) => fkOnDelete(fk) }
      assertEquals(keys, List(List("source_id")))
      assertEquals(policies, List("RESTRICT"))

  test("aliased self links use distinct columns, the real key type and the table override"):
    val source = """service Library {
                   |  entity Branch { id: UUID }
                   |  type Depot = Branch
                   |  state { routes: Depot -> set Branch }
                   |  conventions { Branch.db_table = "offices" }
                   |}""".stripMargin
    SpecFixtures.buildFromSource("self-link", source).map: ir =>
      val files = generated(ir, "go-chi-postgres")
      val sql   = files("migrations/001_initial_schema.up.sql")
      assert(sql.contains("source_id UUID"), sql)
      assert(sql.contains("target_id UUID"), sql)
      assertEquals(sql.split("REFERENCES offices", -1).length, 3, sql)

  test("compile warns when a scalar registry or collection has no link table"):
    val source = """service Library {
                   |  entity Reader { id: Int books: Set[Int] }
                   |  state { readers: Int -> lone Reader }
                   |}""".stripMargin
    SpecFixtures.buildFromSource("manual", source).map: ir =>
      val warnings = RelationStorage.warnings(ir)
      assert(warnings.exists(_.contains("Reader.books")), warnings.toString)
      assert(warnings.exists(_.contains("readers has no entity")), warnings.toString)
      assertEquals(RelationStorage.links(ir).size, 0)
