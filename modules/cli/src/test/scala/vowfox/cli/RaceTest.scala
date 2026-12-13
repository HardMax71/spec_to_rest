package vowfox.cli

import cats.effect.IO
import cats.effect.Resource
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.circe.Json
import io.circe.parser.parse
import munit.CatsEffectSuite
import vowfox.profile.Annotate
import vowfox.testgen.ConcurrentScenario

import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Statement
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*
import scala.util.Using

class RaceTest extends CatsEffectSuite:
  private val log    = Logger.fromFlags(verbose = false, quiet = true)
  private val target = "python-fastapi-sqlite"
  private val directory = Resource.make(IO.blocking(Files.createTempDirectory("vowfox-race")))(
    dir =>
      IO.blocking(
        Using.resource(Files.walk(dir))(_.iterator.asScala.toList.reverse.foreach(Files.delete))
      )
  )

  private class Ledger(db: Path, faulty: Boolean):
    private val ready  = new CyclicBarrier(2)
    private val driver = new org.sqlite.JDBC()
    private def run[A](body: Statement => A): A =
      Using.resource(driver.connect("jdbc:sqlite:" + db.toString, new java.util.Properties())):
        connection =>
          Using.resource(connection.createStatement())(body)

    private def update(sql: String): Int =
      run(_.executeUpdate(sql))

    private def read(sql: String): String =
      run: stmt =>
        Using.resource(stmt.executeQuery(sql)): result =>
          assert(result.next())
          result.getString(1)

    private def overlap(): Unit =
      val _ = ready.await(8, TimeUnit.SECONDS)

    private def increment(): (Int, String) =
      // Both faulty handlers compute from the same old value. The control
      // evaluates the expression in the atomic SQLite update.
      val next = if faulty then (read("SELECT n FROM ledger").toInt + 1).toString else "n + 1"
      overlap()
      val n = read(s"UPDATE ledger SET n = $next RETURNING n")
      (200, s"""{"count":$n}""")

    private def transition(status: String): (Int, String) =
      val predicate = if faulty then "" else " WHERE status = 'READY'"
      overlap()
      val n = update(s"UPDATE ledger SET status = '$status'$predicate")
      if n == 1 then (200, s"""{"book":{"status":"$status"},"unconstrained":"trace"}""")
      else (409, """{"detail":"precondition failed"}""")

    private def handle(path: String): (Int, String) =
      path match
        case "/admin/reset" =>
          val _ = update("CREATE TABLE ledger (n INTEGER, status TEXT)")
          val _ = update("INSERT INTO ledger VALUES (0,'READY')")
          (204, "")
        case "/admin/seed/book" => (201, """{"id":7}""")
        case "/admin/state" =>
          val n      = read("SELECT n FROM ledger")
          val status = read("SELECT status FROM ledger")
          (200, s"""{"count":$n,"books":{"7":{"id":7,"status":"$status"}}}""")
        case "/increment"           => increment()
        case "/books/7/reserve"     => transition("HELD")
        case "/books/7/report-lost" => transition("LOST")
        case _                      => (404, "{}")

    def serve(exchange: HttpExchange): Unit =
      try
        val _       = exchange.getRequestBody.readAllBytes()
        val path    = exchange.getRequestURI.getPath
        val headers = exchange.getRequestHeaders
        val authorized = if path.startsWith("/admin/") then
          headers.getFirst("Authorization") == "Bearer local-fixture"
        else !headers.containsKey("Authorization")
        val (status, text) = if authorized then handle(path) else (401, "{}")
        val bytes          = text.getBytes(StandardCharsets.UTF_8)
        exchange.sendResponseHeaders(status, if status == 204 then -1L else bytes.length.toLong)
        if status != 204 then exchange.getResponseBody.write(bytes)
      catch
        case e: java.sql.SQLException =>
          val _ = System.err.println(e.getMessage)
          exchange.sendResponseHeaders(500, -1L)
      finally exchange.close()

  private def server(dir: Path, faulty: Boolean): Resource[IO, String] =
    for
      pool <- Resource.fromAutoCloseable(IO(Executors.newFixedThreadPool(2)))
      http <-
        Resource.make(IO.blocking(HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0)))(
          server => IO.blocking(server.stop(0))
        )
      _ <- Resource.eval(IO.blocking:
             val ledger = Ledger(dir.resolve("race.db"), faulty)
             http.setExecutor(pool)
             val _ = http.createContext("/", exchange => ledger.serve(exchange))
             http.start()
           )
    yield s"http://127.0.0.1:${http.getAddress.getPort}"

  for
    transition <- List(true, false)
    faulty     <- List(false, true)
  do
    test(s"SQLite overlapping requests, transition = $transition, faulty implementation = $faulty"):
      val spec = if transition then "fixtures/runtime/competing_loans.spec"
      else "fixtures/spec/safe_counter.spec"
      val first  = if transition then "Reserve" else "Increment"
      val second = Option.when(transition)("ReportLost")
      directory.use: dir =>
        server(dir, faulty).use: url =>
          val file = dir.resolve("history.json")
          val row  = dir.resolve("row.json")
          val opts = RaceOptions(
            target,
            first,
            second,
            url,
            Option.when(transition)(row.toString),
            file.toString
          )
          for
            _ <- IO.blocking(Files.writeString(row, """{"id":7,"status":"READY"}"""))
            exit <- Check.withValidatedIR(spec, log): (ir, _, _) =>
                      val service = Annotate.buildProfiledService(ir, target)
                      val pair =
                        ConcurrentScenario.plan(service, first, second.getOrElse(first)).fold(
                          msg => fail(msg),
                          identity
                        )
                      Race.exercise(pair, opts, "local-fixture", log)
            text <- IO.blocking(Files.readString(file))
          yield
            val result = parse(text).fold(e => fail(e.message), identity).hcursor
            assertEquals(exit, if faulty then ExitStatus.Violations else ExitStatus.Ok, text)
            assertEquals(result.get[Boolean]("overlap"), Right(true))
            assert(result.get[List[Json]]("requests").exists(_.size == 2))
            assert(!text.contains("local-fixture"))
            assert(result.get[List[String]]("allowedOrders").exists(_.isEmpty == faulty))

  for extra <- List(false, true) do
    test(
      s"transition planning keeps wire and state names separate and rejects extra effects = $extra"
    ):
      directory.use: dir =>
        val spec = dir.resolve("loans.spec")
        for
          source <- IO.blocking(Files.readString(Path.of("fixtures/runtime/competing_loans.spec")))
          changed = source.replace("status", "loanStatus").replace("id", "isbn")
          contents = Option.when(extra)(changed.replace("state {", "state { total: Int ").replace(
                       "ensures:",
                       "ensures:\n      total' = total + 1"
                     )).getOrElse(changed)
          _ <- IO.blocking(Files.writeString(spec, contents))
          exit <- Check.withValidatedIR(spec.toString, log): (ir, _, _) =>
                    val service = Annotate.buildProfiledService(ir, "ts-express-sqlite")
                    val plan    = ConcurrentScenario.plan(service, "Reserve", "ReportLost")
                    if extra then assert(plan.left.exists(_.contains("effects")), plan.toString)
                    else
                      val call = plan.fold(msg => fail(msg), identity).first
                      val held = Json.fromString("HELD")
                      assertEquals(
                        call.observe(200, Json.obj("loanStatus" -> held)).value,
                        Some(held)
                      )
                      val row      = Json.obj("loan_status" -> held)
                      val snapshot = Json.obj("books" -> Json.obj("7" -> row))
                      assertEquals(call.resource.project(snapshot, Some(7L)), Some(held))
                      assertEquals(
                        call.resource,
                        ConcurrentScenario.Resource.Row(
                          "books",
                          "book",
                          "isbn",
                          "loan_status",
                          "isbn",
                          "isbn",
                          "loanStatus"
                        )
                      )
                    IO.pure(ExitStatus.Ok)
        yield assertEquals(exit, ExitStatus.Ok)
