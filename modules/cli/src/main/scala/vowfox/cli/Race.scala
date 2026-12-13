package vowfox.cli

import cats.effect.IO
import cats.effect.Resource
import cats.syntax.all.*
import io.circe.Json
import io.circe.parser.parse
import vowfox.profile.Annotate
import vowfox.testgen.ConcurrentScenario
import vowfox.testgen.ConcurrentScenario.Call
import vowfox.testgen.ConcurrentScenario.Pair
import vowfox.testgen.ConcurrentScenario.Result

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.TimeUnit

final case class RaceOptions(
    target: String,
    first: String,
    second: Option[String],
    url: String,
    seed: Option[String],
    history: String
)

object Race:
  final private case class Observation(
      call: Call,
      path: String,
      started: Long,
      finished: Long,
      result: Result
  ):
    def json: Json =
      Json.obj(
        "operation" -> Json.fromString(call.operation),
        "method"    -> Json.fromString(call.method),
        "path"      -> Json.fromString(path),
        "startNs"   -> Json.fromLong(started),
        "finishNs"  -> Json.fromLong(finished),
        "status"    -> Json.fromInt(result.status),
        "value"     -> result.value.getOrElse(Json.Null)
      )

  def run(spec: String, opts: RaceOptions, log: Logger): IO[ExitStatus] =
    Check.withValidatedIR(spec, log): (ir, _, _) =>
      val service = Annotate.buildProfiledService(ir, opts.target)
      ConcurrentScenario.plan(service, opts.first, opts.second.getOrElse(opts.first)) match
        case Left(reason) => IO(log.error(reason)).as(ExitStatus.Violations)
        case Right(pair) =>
          sys.env.get("ADMIN_TOKEN").filter(_.nonEmpty) match
            case None => IO(log.error("set ADMIN_TOKEN for the disposable test service")).as(
                ExitStatus.Backend
              )
            case Some(token) => exercise(pair, opts, token, log)

  private[cli] def exercise(
      pair: Pair,
      opts: RaceOptions,
      token: String,
      log: Logger
  ): IO[ExitStatus] =
    val client = Resource.fromAutoCloseable(IO.blocking(
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()
    ))
    client.use(http => Session(http, token, opts, pair).run(log)).handleErrorWith: error =>
      IO(log.error(s"concurrent test failed: ${error.getMessage}")).as(ExitStatus.Backend)

  private class Session(http: HttpClient, token: String, opts: RaceOptions, pair: Pair):
    private val base     = opts.url.stripSuffix("/")
    private val resource = pair.first.resource

    private def request(
        method: String,
        path: String,
        data: Option[Json],
        admin: Boolean
    ): HttpRequest =
      val builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(15))
      if admin then
        val _ = builder.header("Authorization", "Bearer " + token)
      val payload = data.fold(HttpRequest.BodyPublishers.noBody()): body =>
        val _ = builder.header("Content-Type", "application/json")
        HttpRequest.BodyPublishers.ofString(body.noSpaces)
      builder.method(method, payload).build()

    private def send(req: HttpRequest): IO[(Int, Json)] =
      IO.interruptible:
        val response = http.send(req, HttpResponse.BodyHandlers.ofString())
        response.statusCode() -> parse(response.body()).getOrElse(Json.Null)

    private def admin(path: String, status: Int, body: Option[Json] = None): IO[Json] =
      val method = if path == "state" then "GET" else "POST"
      send(request(method, "/admin/" + path, body, true)).flatMap: (code, json) =>
        if code == status then IO.pure(json)
        else IO.raiseError(new IllegalStateException(s"admin $path returned $code"))

    private def prepare: IO[Option[Long]] =
      resource match
        case _: ConcurrentScenario.Resource.Counter =>
          if opts.seed.isDefined then
            IO.raiseError(new IllegalArgumentException("counters use the reset state"))
          else admin("reset", 204).as(None)
        case ConcurrentScenario.Resource.Row(_, entity, _, _, primary, responseKey, _) =>
          for
            file <- IO.fromOption(opts.seed)(
                      new IllegalArgumentException("a transition needs --seed FILE")
                    )
            text     <- IO.blocking(Files.readString(Path.of(file)))
            row      <- IO.fromEither(parse(text))
            key      <- IO.fromEither(row.hcursor.get[Long](primary))
            _        <- admin("reset", 204)
            inserted <- admin(s"seed/$entity", 201, Some(row))
            _ <- IO.raiseUnless(inserted.hcursor.get[Long](responseKey).contains(key))(
                   new IllegalArgumentException("seed did not retain the requested ID")
                 )
          yield Some(key)

    private def read(id: Option[Long]): IO[Json] =
      admin("state", 200).flatMap(snapshot =>
        IO.fromOption(resource.project(snapshot, id))(
          new IllegalStateException("missing or malformed state projection")
        )
      )

    private def concurrent(id: Option[Long]): IO[(Observation, Observation)] =
      val ready = new CyclicBarrier(2)
      val start = System.nanoTime()
      def invoke(call: Call): IO[Observation] =
        val path    = call.endpoint(id)
        val message = request(call.method, path, None, false)
        for
          _        <- IO.interruptible(ready.await(10, TimeUnit.SECONDS))
          begin    <- IO(System.nanoTime() - start)
          response <- send(message).attempt
          end      <- IO(System.nanoTime() - start)
        yield Observation(
          call,
          path,
          begin,
          end,
          response.fold(_ => Result(0, None), (s, j) => call.observe(s, j))
        )
      (invoke(pair.first), invoke(pair.second)).parTupled

    def run(log: Logger): IO[ExitStatus] =
      for
        uri  <- IO(URI.create(base))
        local = Set("localhost", "127.0.0.1", "[::1]").contains(uri.getHost)
        _ <- IO.raiseUnless((uri.getScheme == "https" || (uri.getScheme == "http" && local)) &&
               Option(uri.getHost).nonEmpty && Option(uri.getUserInfo).isEmpty &&
               Option(uri.getQuery).isEmpty && Option(uri.getFragment).isEmpty)(
               new IllegalArgumentException(
                 "use HTTPS or a loopback HTTP address for the disposable service"
               )
             )
        _ <- IO.raiseWhen(opts.seed.exists(path =>
               Path.of(path).toAbsolutePath.normalize().equals(
                 Path.of(opts.history).toAbsolutePath.normalize()
               )
             ))(
               new IllegalArgumentException("the history and seed must be different files")
             )
        id     <- prepare
        before <- read(id)
        _ <- IO.raiseUnless(
               List(pair.first, pair.second).forall(_.advance(before).exists(_.nonEmpty))
             )(
               new IllegalArgumentException("both operations must be enabled in the initial state")
             )
        observations <- concurrent(id)
        (a, b)        = observations
        after        <- read(id).attempt
        overlap       = a.started < b.finished && b.started < a.finished
        orders        = after.toOption.toList.flatMap(pair.allowed(before, _, a.result, b.result))
        complete      = after.isRight && a.result.status != 0 && b.result.status != 0
        outcome = if !complete then "incomplete"
                  else if !overlap then "no overlap"
                  else if orders.isEmpty then "violation" else "serializable sample"
        history = Json.obj(
                    "target"        -> Json.fromString(opts.target),
                    "before"        -> before,
                    "requests"      -> Json.arr(a.json, b.json),
                    "after"         -> after.getOrElse(Json.Null),
                    "overlap"       -> Json.fromBoolean(overlap),
                    "allowedOrders" -> Json.fromValues(orders.map(Json.fromString)),
                    "outcome"       -> Json.fromString(outcome)
                  )
        _ <- IO.blocking:
               val file = Path.of(opts.history).toAbsolutePath
               val _    = Files.createDirectories(file.getParent)
               val _    = Files.writeString(file, history.spaces2 + "\n")
               log.info(s"concurrent requests: $outcome ($file)")
      yield
        if !complete || !overlap then ExitStatus.Backend
        else if orders.isEmpty then ExitStatus.Violations else ExitStatus.Ok
