package vowfox.verify.z3

import cats.data.EitherT
import cats.effect.IO
import cats.syntax.all.*
import vowfox.ir.VerifyError
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.verify.CheckStatus
import vowfox.verify.Consistency
import vowfox.verify.VerificationConfig

enum TraceQuery derives CanEqual:
  case Reach(predicate: String)
  case Deadlock
  case Temporal(name: String)

final case class TraceRequest(
    initial: String,
    query: TraceQuery,
    steps: Int,
    fair: List[String] = Nil
)

final case class TraceStep(
    operation: String,
    inputs: Map[String, String],
    outputs: Map[String, String]
)
final case class TracePath(
    states: List[Map[String, String]],
    actions: List[TraceStep],
    loopStart: Option[Int]
)
final case class TraceReport(
    kind: String,
    outcome: String,
    satisfied: Boolean,
    path: Option[TracePath],
    fairness: List[String]
)

private[z3] enum SearchKind(val label: String) derives CanEqual:
  case Reach      extends SearchKind("reach")
  case Deadlock   extends SearchKind("deadlock")
  case Always     extends SearchKind("always")
  case Eventually extends SearchKind("eventually")

object BoundedTrace:
  private type Result[A] = EitherT[IO, VerifyError, A]

  def run(
      ir: ServiceIRFull,
      request: TraceRequest,
      config: VerificationConfig = VerificationConfig.Default
  ): IO[Either[VerifyError, TraceReport]] =
    plan(ir, request) match
      case Left(problem) => IO.pure(Left(VerifyError.Build(problem, None)))
      case Right((kind, initial, target, fair)) =>
        val checked = Consistency.inlineService(ir)
        val compiled =
          for
            base  <- translated(Translator.translate(checked))
            start <- condition(ir, initial)
            goal  <- condition(ir, target)
            actions <-
              svcOperations(checked).traverse: op =>
                translated(Translator.translateOperationResult(checked, op, universal = false))
                  .map(operName(op) -> _)
            encoding <-
              EitherT.fromEither[IO](TraceEncoding.create(base, start, goal, actions, kind, fair))
          yield encoding
        compiled.value.flatMap:
          case Left(err) => IO.pure(Left(err))
          case Right(encoding) =>
            WasmBackend.make.use(backend => search(backend, encoding, request.steps, config).value)

  private def plan(
      ir: ServiceIRFull,
      request: TraceRequest
  ): Either[String, (SearchKind, expr, expr, List[String])] =
    def predicate(name: String): Either[String, expr] =
      svcPredicates(ir).find(p => prdName(p) == name && prdParams(p).isEmpty)
        .map(prdBody).toRight(s"expected a zero-argument predicate '$name'")

    val query = request.query match
      case TraceQuery.Reach(name) => predicate(name).map(SearchKind.Reach -> _)
      case TraceQuery.Deadlock    => Right((SearchKind.Deadlock, BoolLitF(true, None)))
      case TraceQuery.Temporal(name) =>
        svcTemporals(ir).find(t => tmpName(t) == name).map(tmpBody) match
          case Some(TbAlways(body))     => Right((SearchKind.Always, body))
          case Some(TbEventually(body)) => Right((SearchKind.Eventually, body))
          case _                        => Left(s"expected an always or eventually declaration '$name'")
    val declared   = svcTemporals(ir).map(tmpBody).collect { case TbFairness(IdentifierF(n, _)) => n }
    val operations = svcOperations(ir).map(operName).toSet
    for
      _ <-
        Either.cond(request.steps >= 0 && request.steps <= 64, (), "steps must be between 0 and 64")
      start <- predicate(request.initial)
      q     <- query
      _ <- Either.cond(
             q._1 == SearchKind.Eventually || request.fair.isEmpty,
             (),
             "--fair requires an eventually query"
           )
      fair = if q._1 == SearchKind.Eventually then (request.fair ++ declared).distinct else Nil
      _   <- fair.find(n => !operations(n)).toLeft(()).left.map(n => s"unknown fair operation '$n'")
    yield (q._1, start, q._2, fair)

  private def translated(script: IO[Either[VerifyError.Translator, Z3Script]]): Result[Z3Script] =
    EitherT(script).leftWiden[VerifyError]

  private def condition(ir: ServiceIRFull, e: expr): Result[Z3Script] =
    val body = Consistency.inlineExpr(svcFunctions(ir), svcPredicates(ir), e)
    translated(Translator.translate(ir.copy(
      i = List(InvariantDeclFull(None, body, spanOf(e))),
      k = Nil
    )))

  private def search(
      backend: WasmBackend,
      encoding: TraceEncoding,
      steps: Int,
      cfg: VerificationConfig
  ): Result[TraceReport] =
    def solve(script: Z3Script): Result[Option[SmokeCheckResult]] =
      EitherT(backend.check(script, cfg.copy(captureModel = true))).leftWiden[VerifyError].flatMap:
        r =>
          r.status match
            case CheckStatus.Sat if r.model.nonEmpty => EitherT.rightT(Some(r))
            case CheckStatus.Unsat                   => EitherT.rightT(None)
            case _ =>
              EitherT.leftT(VerifyError.Backend("trace query undecided or model unavailable", None))

    def report(outcome: String, ok: Boolean, path: Option[TracePath]): TraceReport =
      TraceReport(encoding.kind.label, outcome, ok, path, encoding.fair)

    def visit(depth: Int): Result[TraceReport] =
      val reaching = encoding.kind == SearchKind.Reach
      solve(encoding.query(depth)).flatMap:
        case Some(model) =>
          EitherT.fromEither[IO](encoding.decode(model, depth)).map: path =>
            report(if reaching then "witness" else "counterexample", reaching, Some(path))
        case None if depth == steps =>
          EitherT.rightT(report("no-match-within-bound", !reaching, None))
        case None => visit(depth + 1)

    solve(encoding.initial).flatMap:
      case None    => EitherT.rightT(report("no-initial-state", false, None))
      case Some(_) => visit(0)
