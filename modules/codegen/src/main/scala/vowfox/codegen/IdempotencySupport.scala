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
    def invalidCreate(op: ProfiledOperation): Boolean =
      !direct(op) || op.endpoint.bodyParams.isEmpty || svcOperations(service.ir).exists(o =>
        operName(o) == op.operationName && operRequires(o).nonEmpty
      )
    val enabled  = service.operations.filter(o => o.idempotencyKey || o.asyncJob || o.webhook)
    val writes   = enabled.exists(_.idempotencyKey)
    val jobs     = enabled.exists(_.asyncJob)
    val jobTable = vowfox.convention.AsyncJobs.tableName
    val hooks    = enabled.exists(_.webhook)
    val reserved = vowfox.convention.Webhooks.tables.map(tableName).find(name =>
      schemaTables(service.schema).count(t => tableName(t).equalsIgnoreCase(name)) != 1
    )
    val indexNames = schemaTables(service.schema).flatMap(tableIndexes).map(indexName)
    val reservedIndex = vowfox.convention.Webhooks.tables.flatMap(tableIndexes).map(indexName)
      .find(name => indexNames.count(_.equalsIgnoreCase(name)) != 1)
    val handlers = service.operations.map(_.handlerName)
    if enabled.isEmpty then None
    else if target.language != "python" || !Set("sqlite", "postgres")(target.database) then
      val features =
        List(
          Option.when(writes)("idempotency_key"),
          Option.when(jobs)("async"),
          Option.when(hooks)("webhook")
        ).flatten
      Some(s"${features.mkString(" and ")} supported only on FastAPI with SQLite or PostgreSQL")
    else if jobs && schemaTables(service.schema).count(t =>
        tableName(t).equalsIgnoreCase(jobTable)
      ) != 1
    then
      Some(s"Reserved table name: $jobTable")
    else if jobs && service.endpoints.exists(ep => ep.path.startsWith("/jobs/")) then
      Some("async reserves the /jobs/ path prefix")
    else if enabled.exists(op => op.asyncJob && op.idempotencyKey) then
      Some("async jobs provide their own retry key. Omit idempotency_key on the same operation")
    else if writes && tables != 1 then Some(s"Reserved table name: ${Idempotency.tableName}")
    else if enabled.exists(op => op.asyncJob && op.webhook) then
      Some("Use async and webhook on separate operations")
    else if hooks && handlers.distinct.size != handlers.size then
      Some("webhook requires distinct operation names after snake case conversion")
    else if hooks && reservedIndex.isDefined then
      reservedIndex.map(name => s"Reserved index name: $name")
    else if hooks && reserved.isDefined then reserved.map(name => s"Reserved table name: $name")
    else if hooks && service.endpoints.exists(ep => ep.path.startsWith("/subscriptions/")) then
      Some("webhook reserves the /subscriptions/ path prefix")
    else
      enabled.collectFirst:
        case op if op.requiresAuth.size != 1 || !op.requiresAuth.forall(jwt) =>
          s"${op.operationName} needs one JWT bearer scheme with a subject"
        case op
            if op.asyncJob && (invalidCreate(op) || op.requestBodyFields.exists(f =>
              isSensitiveField(f.columnName)
            )) =>
          s"${op.operationName}.async requires a direct POST create with a generated id, non-sensitive body and no preconditions"
        case op if op.webhook && invalidCreate(op) =>
          s"${op.operationName}.webhook requires a direct POST create with a generated id, body and no preconditions"
        case op if !direct(op) =>
          s"${op.operationName}.idempotency_key needs a direct POST create (200 or 201) with a database-generated id or a direct DELETE by key (200 or 204)"
