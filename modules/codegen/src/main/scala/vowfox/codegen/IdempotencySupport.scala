package vowfox.codegen

import vowfox.convention.Idempotency
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledOperation
import vowfox.profile.ProfiledService

object IdempotencySupport:
  def unsupported(service: ProfiledService): Option[String] =
    val target = service.profile
    val tables =
      schemaTables(service.schema).count(t => tableName(t).equalsIgnoreCase(Idempotency.tableName))
    val jwt      = svcSecurity(service.ir).filter(s => AuthSchemes.isJwt(ssdKind(s))).map(ssdName).toSet
    val entities = service.entities.map(e => e.entityName -> e).toMap
    def direct(op: ProfiledOperation): Boolean =
      op.targetEntity.flatMap(entities.get).exists: entity =>
        val simple = op.endpoint.queryParams.isEmpty && op.dafnyMethod.isEmpty
        OperationContext.from(op, entity).routeKind match
          case _: RkCreate =>
            simple && op.endpoint.pathParams.isEmpty && Set(200, 201)(op.endpoint.successStatus) &&
            (op.endpoint.method match { case _: POST => true; case _ => false }) &&
            !entity.fields.exists(_.fieldName == "id")
          case _: RkDelete =>
            simple && op.endpoint.pathParams.size == 1 && op.endpoint.bodyParams.isEmpty &&
            Set(200, 204)(op.endpoint.successStatus) && (op.endpoint.method match {
              case _: DELETE => true; case _ => false
            }) &&
            !op.endpoint.pathParams.exists(p =>
              Set("request", "claims", "idempotency_key", "session")(p.name)
            )
          case _ => false
    val enabled = service.operations.filter(_.idempotencyKey)
    if enabled.isEmpty then None
    else if target.language != "python" || !Set("sqlite", "postgres")(target.database) then
      Some("idempotency_key requires FastAPI with SQLite or PostgreSQL")
    else if tables != 1 then Some(s"Reserved table name: ${Idempotency.tableName}")
    else
      enabled.collectFirst:
        case op if op.requiresAuth.size != 1 || !op.requiresAuth.forall(jwt) =>
          s"${op.operationName}.idempotency_key needs one JWT bearer scheme with a subject"
        case op if !direct(op) =>
          s"${op.operationName}.idempotency_key needs a direct POST create (200 or 201) with a database-generated id or a direct DELETE by key (200 or 204)"
