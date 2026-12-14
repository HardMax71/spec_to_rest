package vowfox.testgen

import io.circe.Json
import vowfox.codegen.AdminModel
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
    case Row(
        state: String,
        entity: String,
        key: String,
        field: String,
        primary: String,
        seedResponse: String,
        response: String
    )

    def project(snapshot: Json, id: Option[Long]): Option[Json] =
      this match
        case Counter(name) => snapshot.hcursor.downField(name).focus.filter(_.isNumber)
        case Row(state, _, _, field, _, _, _) =>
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
      advance: Json => Either[String, Option[Json]],
      conflict: Int = 409
  ):
    def endpoint(id: Option[Long]): String =
      resource match
        case Resource.Row(_, _, key, _, _, _, _) =>
          id.fold(path)(value => path.replace(s"{$key}", value.toString))
        case _ => path

    def observe(status: Int, payload: Json): Result =
      val value = resource match
        case Resource.Counter(name) => payload.hcursor.downField(name).focus
        case Resource.Row(_, _, _, _, _, _, field) =>
          output.flatMap(name =>
            payload.hcursor.downField(name).downField(field).focus
              .orElse(payload.hcursor.downField(field).focus)
          ).filter(_.isString)
      Result(status, value)

    private[testgen] def applyResult(before: Json, result: Result): Option[Json] =
      advance(before).toOption.flatMap:
        case None => Option.when(result.status == conflict)(before)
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
              case None       => transition(service, op)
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
      step,
      ep.guards.conflict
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

  private def transition(service: ProfiledService, op: ProfiledOperation): Either[String, Call] =
    val ir   = service.ir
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
      binding <- AdminModel.seedBindings(decl, ir).find(b =>
                   b.input == key && b.state == state && entName(b.entity) == trnEntity(td)
                 ).toRight(unsupported)
      result <- transitionResult(decl, state, key, trnField(td), trlTo(rule))
    yield
      val column  = Naming.toColumnName(trnField(td))
      val primary = Naming.toColumnName(binding.key)
      val row = Resource.Row(
        state,
        Naming.toSnakeCase(trnEntity(td)),
        key,
        column,
        primary,
        if service.profile.language == "go" then primary else binding.key,
        if service.profile.language == "ts" then trnField(td) else column
      )
      operation(op, row, result): prior =>
        prior.asString.toRight("expected a stored enum status").map: status =>
          Option.when(status == trlFrom(rule))(Json.fromString(trlTo(rule)))

  // A single transition contributes membership and the destination status.
  // Accept an optional copy of the old row with just that assignment, and
  // the corresponding singleton update. Other effects need a larger oracle.
  private def transitionResult(
      decl: operation_decl,
      state: String,
      key: String,
      field: String,
      destination: String
  ): Either[String, Option[String]] =
    val clauses = flattenEnsures(operEnsures(decl))
    val (outputs, other) = clauses.partitionMap:
      case BinaryOpF(
            BEq(),
            IdentifierF(n, _),
            WithF(
              IndexF(PreF(IdentifierF(`state`, _), _), IdentifierF(`key`, _), _),
              change :: Nil,
              _
            ),
            _
          )
          if operOutputs(decl).exists(p => prmName(p) == n) && fasName(
            change
          ) == field && enumMatches(fasValue(change), destination) => Left(n)
      case e => Right(e)
    def supported(e: expr): Boolean =
      e match
        case BinaryOpF(BIn(), IdentifierF(`key`, _), PrimeF(IdentifierF(`state`, _), _), _) => true
        case BinaryOpF(
              BEq(),
              FieldAccessF(
                IndexF(PrimeF(IdentifierF(`state`, _), _), IdentifierF(`key`, _), _),
                `field`,
                _
              ),
              v,
              _
            ) => enumMatches(v, destination)
        case BinaryOpF(
              BEq(),
              PrimeF(IdentifierF(`state`, _), _),
              BinaryOpF(
                BAdd(),
                PreF(IdentifierF(`state`, _), _),
                MapLiteralF(MapEntryFull(IdentifierF(`key`, _), IdentifierF(n, _), _) :: Nil, _),
                _
              ),
              _
            ) => outputs.contains(n)
        case _ => isTrueLit(e)
    Either.cond(
      outputs.size <= 1 && other.forall(supported),
      outputs.headOption,
      s"${operName(decl)} has effects outside the single status transition"
    )

  private def enumMatches(value: expr, expected: String): Boolean =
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
        s == state && k == key && f == field && enumMatches(rhs, source)
      case _ => false
