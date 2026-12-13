package vowfox.testgen

import io.circe.Json
import vowfox.codegen.ScalarOpView
import vowfox.codegen.ScalarOps
import vowfox.ir.HttpMethods
import vowfox.ir.Naming
import vowfox.ir.TransitionContracts
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledOperation
import vowfox.profile.ProfiledService

object ConcurrentScenario:
  enum Resource derives CanEqual:
    case Counter(name: String)
    case Row(state: String, entity: String, key: String, field: String)

    def project(snapshot: Json, id: Option[Long]): Option[Json] =
      this match
        case Counter(name) => snapshot.hcursor.downField(name).focus.filter(_.isNumber)
        case Row(state, _, _, field) =>
          id.flatMap(k =>
            snapshot.hcursor.downField(state).downField(k.toString)
              .downField(field).focus.filter(_.isString)
          )

  final case class Result(status: Int, value: Option[Json])
  final case class Call(
      operation: String,
      method: String,
      path: String,
      success: Int,
      resource: Resource,
      output: Option[String],
      advance: Json => Either[String, Option[Json]]
  ):
    def endpoint(id: Option[Long]): String =
      resource match
        case Resource.Row(_, _, key, _) =>
          id.fold(path)(value => path.replace(s"{$key}", value.toString))
        case _ => path

    def observe(status: Int, payload: Json): Result =
      val value = resource match
        case Resource.Counter(name) => payload.hcursor.downField(name).focus
        case Resource.Row(_, _, _, field) =>
          output.flatMap(name =>
            payload.hcursor.downField(name).downField(field).focus
              .orElse(payload.hcursor.downField(field).focus)
          ).filter(_.isString)
      Result(status, value)

    private[testgen] def applyResult(before: Json, result: Result): Option[Json] =
      advance(before).toOption.flatMap:
        case None => Option.when(result.status == 409)(before)
        case Some(next) =>
          val outputMatches = resource match
            case Resource.Counter(_) => result.value.contains(next)
            case _: Resource.Row     => output.isEmpty || result.value.contains(next)
          Option.when(result.status == success && outputMatches)(next)

  final case class Pair(first: Call, second: Call):
    def allowed(before: Json, after: Json, left: Result, right: Result): List[String] =
      def order(a: Call, b: Call, one: Result, two: Result): Boolean =
        a.applyResult(before, one).flatMap(b.applyResult(_, two)).contains(after)
      List(
        Option.when(order(first, second, left, right))("1,2"),
        Option.when(order(second, first, right, left))("2,1")
      ).flatten

  def plan(service: ProfiledService, first: String, second: String): Either[String, Pair] =
    def call(name: String): Either[String, Call] =
      service.operations.find(_.operationName == name).toRight(s"unknown operation $name").flatMap:
        op =>
          if op.requiresAuth.nonEmpty then
            Left("authenticated operations need caller-specific setup")
          else
            ScalarOps.views(service).find(_.operation.operationName == name) match
              case Some(view) => counter(view)
              case None       => transition(service.ir, op)
    for
      a <- call(first)
      b <- call(second)
      _ <- Either.cond(
             a.resource == b.resource,
             (),
             "the two operations must change the same resource"
           )
    yield Pair(a, b)

  private def operation(op: ProfiledOperation, resource: Resource, output: Option[String] = None)(
      step: Json => Either[String, Option[Json]]
  ): Call =
    val ep = op.endpoint
    Call(
      op.operationName,
      HttpMethods.lower(ep.method).toUpperCase(java.util.Locale.ROOT),
      ep.path,
      ep.successStatus,
      resource,
      output,
      step
    )

  private def compute(expression: scalar_rhs, x: BigInt): BigInt =
    expression match
      case SrLit(n)    => n
      case SrSelf()    => x
      case SrAdd(l, r) => compute(l, x) + compute(r, x)
      case SrSub(l, r) => compute(l, x) - compute(r, x)
      case SrMul(l, r) => compute(l, x) * compute(r, x)

  private def counter(view: ScalarOpView): Either[String, Call] =
    view.updates match
      case update :: Nil if view.guards.forall(_.specName == update.specName) =>
        Right(operation(view.operation, Resource.Counter(update.specName)): prior =>
          prior.asNumber.flatMap(_.toBigInt).toRight("expected an integer counter").map: n =>
            val enabled = view.guards.forall: guard =>
              guard.cmp match
                case ScEq()  => n == guard.lit
                case ScNeq() => n != guard.lit
                case ScLt()  => n < guard.lit
                case ScLe()  => n <= guard.lit
                case ScGt()  => n > guard.lit
                case ScGe()  => n >= guard.lit
            Option.when(enabled)(Json.fromBigInt(compute(update.rhs, n)))
        )
      case _ => Left("expected one counter update with guards on the same field")

  private def transition(ir: ServiceIRFull, op: ProfiledOperation): Either[String, Call] =
    val name = op.operationName
    val entries = TransitionContracts.grouped(ir).flatMap: td =>
      trnRules(td).filter(r => trlVia(r) == name).map(td -> _)
    val unsupported = s"$name needs a single unguarded transition with one integer row key"
    for
      edge <- entries match
                case (td, r) :: Nil if trlGuard(r).isEmpty => Right(td -> r)
                case _                                     => Left(unsupported)
      (td, rule) = edge
      decl      <- svcOperations(ir).find(d => operName(d) == name).toRight(unsupported)
      key <- op.endpoint.pathParams match
               case p :: Nil if operInputs(decl).size == 1 => Right(p.name)
               case _                                      => Left(unsupported)
      terms = flattenAndAll(operRequires(decl)).filterNot(isTrueLit)
      state <- terms.flatMap(keyExistencePair).collect {
                 case (k, s) if k == key && StateKeys.intKeyed(ir).contains(s) => s
               }.distinct match
                 case s :: Nil => Right(s)
                 case _        => Left(unsupported)
      _ <- Either.cond(
             terms.forall(e =>
               keyExistencePair(e).contains(key -> state) ||
                 matchesSource(e, state, key, trnField(td), trlFrom(rule))
             ),
             (),
             unsupported
           )
    yield
      val row = Resource.Row(
        state,
        Naming.toSnakeCase(trnEntity(td)),
        key,
        Naming.toColumnName(trnField(td))
      )
      val result = flattenEnsures(operEnsures(decl)).collectFirst:
        case BinaryOpF(BEq(), IdentifierF(n, _), WithF(_, changes, _), _)
            if operOutputs(decl).exists(p => prmName(p) == n) &&
              changes.exists(c => fasName(c) == trnField(td) && member(fasValue(c), trlTo(rule))) =>
          n
      operation(op, row, result): prior =>
        prior.asString.toRight("expected a stored enum status").map: status =>
          Option.when(status == trlFrom(rule))(Json.fromString(trlTo(rule)))

  private def member(value: expr, expected: String): Boolean =
    value match
      case IdentifierF(v, _)    => v == expected
      case EnumAccessF(_, v, _) => v == expected
      case _                    => false

  private def matchesSource(
      e: expr,
      state: String,
      key: String,
      field: String,
      source: String
  ): Boolean =
    e match
      case BinaryOpF(
            BEq(),
            FieldAccessF(IndexF(IdentifierF(s, _), IdentifierF(k, _), _), f, _),
            rhs,
            _
          ) =>
        s == state && k == key && f == field && member(rhs, source)
      case _ => false
