package vowfox.codegen.openapi

import vowfox.codegen.AdminModel
import vowfox.codegen.EmitShared
import vowfox.codegen.JavaValues
import vowfox.codegen.OperationContext
import vowfox.codegen.Pagination
import vowfox.codegen.ScalarOpView
import vowfox.codegen.ScalarOps
import vowfox.codegen.ScalarStateFieldView
import vowfox.convention.FieldRefinements
import vowfox.convention.ParamSpec
import vowfox.ir.Naming
import vowfox.ir.PrettyPrint
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.ir.idx
import vowfox.profile.ProfiledEntity
import vowfox.profile.ProfiledOperation
import vowfox.profile.ProfiledService

final case class SchemaObject(
    `type`: Option[List[String]] = None,
    format: Option[String] = None,
    minLength: Option[Int] = None,
    maxLength: Option[Int] = None,
    minimum: Option[Double] = None,
    maximum: Option[Double] = None,
    exclusiveMinimum: Option[Double] = None,
    exclusiveMaximum: Option[Double] = None,
    minItems: Option[Int] = None,
    maxItems: Option[Int] = None,
    pattern: Option[String] = None,
    enum_ : Option[List[String]] = None,
    items: Option[SchemaObject] = None,
    ref: Option[String] = None,
    required: Option[List[String]] = None,
    properties: Option[Map[String, SchemaObject]] = None,
    additionalProperties: Option[SchemaObjectOrBool] = None,
    anyOf: Option[List[SchemaObject]] = None,
    description: Option[String] = None,
    includeNullInEnum: Boolean = false
)

sealed trait SchemaObjectOrBool derives CanEqual
final case class SOBSchema(schema: SchemaObject) extends SchemaObjectOrBool
final case class SOBBool(v: Boolean)             extends SchemaObjectOrBool

private[openapi] object SchemaObjectAdapter:

  def fromLifted(s: schema_object): SchemaObject = s match
    case lifted: vowfox.ir.generated.VowfoxGenerated.SchemaObject =>
      SchemaObject(
        `type` = lifted.a,
        format = lifted.b,
        minLength = lifted.c.map(asInt),
        maxLength = lifted.d.map(asInt),
        minimum = lifted.e.map(decimalToDouble),
        maximum = lifted.f.map(decimalToDouble),
        exclusiveMinimum = lifted.g.map(decimalToDouble),
        exclusiveMaximum = lifted.h.map(decimalToDouble),
        minItems = lifted.i.map(asInt),
        maxItems = lifted.j.map(asInt),
        pattern = lifted.k.map(FieldRefinements.fullMatch),
        enum_ = lifted.l,
        items = lifted.m.map(fromLifted),
        ref = lifted.n,
        required = lifted.o,
        properties = lifted.p.map(_.iterator.map((k, v) => k -> fromLifted(v)).toMap),
        additionalProperties = lifted.q.map(fromLiftedSOB),
        anyOf = lifted.r.map(_.map(fromLifted)),
        description = lifted.s,
        includeNullInEnum = lifted.t
      )

  private def fromLiftedSOB(sob: schema_object_or_bool): SchemaObjectOrBool = sob match
    case ls: vowfox.ir.generated.VowfoxGenerated.SOBSchema => SOBSchema(fromLifted(ls.a))
    case lb: vowfox.ir.generated.VowfoxGenerated.SOBBool   => SOBBool(lb.a)

  private def asInt(i: BigInt): Int =
    i.toInt

  private def decimalToDouble(d: decimal_lit): Double = d match
    case DecimalLit(m, e) =>
      BigDecimal(m.bigInteger, -e.toInt).doubleValue

final case class ParameterObject(
    name: String,
    in: String,
    required: Boolean,
    description: Option[String],
    schema: SchemaObject
)

final case class EncodingObject(contentType: String)
final case class MediaTypeObject(
    schema: SchemaObject,
    encoding: Option[Map[String, EncodingObject]] = None
)
final case class HeaderObject(description: Option[String], schema: SchemaObject)

final case class RequestBodyObject(
    required: Boolean,
    description: Option[String],
    content: Map[String, MediaTypeObject]
)

final case class ResponseObject(
    description: String,
    headers: Option[Map[String, HeaderObject]],
    content: Option[Map[String, MediaTypeObject]]
)

final case class OperationObject(
    operationId: String,
    summary: Option[String],
    description: Option[String],
    tags: List[String],
    parameters: Option[List[ParameterObject]],
    requestBody: Option[RequestBodyObject],
    responses: Map[String, ResponseObject],
    security: Option[List[Map[String, List[String]]]] = None
)

final case class SecuritySchemeObject(
    `type`: String,
    scheme: Option[String] = None,
    bearerFormat: Option[String] = None,
    in_ : Option[String] = None,
    name: Option[String] = None,
    description: Option[String] = None
)

final case class PathItemObject(
    get: Option[OperationObject] = None,
    post: Option[OperationObject] = None,
    put: Option[OperationObject] = None,
    patch: Option[OperationObject] = None,
    delete: Option[OperationObject] = None
)

final case class ComponentsObject(
    schemas: Map[String, SchemaObject],
    securitySchemes: Option[Map[String, SecuritySchemeObject]] = None
)
final case class InfoObject(title: String, version: String, description: Option[String])
final case class ServerObject(url: String, description: Option[String])
final case class TagObject(name: String, description: Option[String])

final case class TemporalAnnotation(kind: String, expr: String)

final case class OpenApiDocument(
    openapi: String,
    info: InfoObject,
    servers: List[ServerObject],
    paths: Map[String, PathItemObject],
    components: ComponentsObject,
    tags: List[TagObject],
    xInvariant: Option[Map[String, String]] = None,
    xTemporal: Option[Map[String, TemporalAnnotation]] = None,
    webhooks: Option[Map[String, PathItemObject]] = None
)

final case class BuildContext(
    aliasMap: Map[String, type_alias_decl],
    enumMap: Map[String, enum_decl],
    entityDecls: Map[String, entity_decl],
    aliasAList: List[(String, type_alias_decl)],
    enumAList: List[(String, enum_decl)],
    entityNamesList: List[String],
    fastapi: Boolean = false
)

// -- Schema generation ----------------------------------------

final case class FieldSchema(schema: SchemaObject, nullable: Boolean)

object Schema:

  def fieldToSchema(
      typeExpr: type_expr,
      constraint: Option[expr],
      ctx: BuildContext
  ): FieldSchema =
    val (lifted, nullable) = vowfox.ir.generated.VowfoxGenerated.fieldToSchema(
      typeExpr,
      constraint,
      ctx.aliasAList,
      ctx.enumAList,
      ctx.entityNamesList
    )
    FieldSchema(SchemaObjectAdapter.fromLifted(lifted), nullable)

  def boundInteger(schema: SchemaObject, range: (Long, Long)): SchemaObject =
    val (lo, hi) = range
    if !schema.`type`.exists(_.contains("integer")) then schema
    else if hi == Long.MaxValue then schema.copy(format = Some("int64"))
    else
      val min = if schema.exclusiveMinimum.exists(_ >= lo.toDouble) then schema.minimum
      else Some(schema.minimum.fold(lo.toDouble)(_.max(lo.toDouble)))
      val max = if schema.exclusiveMaximum.exists(_ <= hi.toDouble) then schema.maximum
      else Some(schema.maximum.fold(hi.toDouble)(_.min(hi.toDouble)))
      schema.copy(minimum = min, maximum = max)

  def makeNullable(schema: SchemaObject): SchemaObject =
    decideNullable(schema.ref, schema.`type`) match
      case _: NdNoop => schema
      case _: NdWrapAnyOfNull =>
        SchemaObject(anyOf = Some(List(schema, SchemaObject(`type` = Some(List("null"))))))
      case _: NdAppendNull =>
        schema.copy(`type` = schema.`type`.map(_ :+ "null"))

// -- Components / Paths / Build / Serialize --------------------

object Components:

  def buildComponents(profiled: ProfiledService, ctx: BuildContext): ComponentsObject =
    val schemas = collection.mutable.LinkedHashMap.empty[String, SchemaObject]
    schemas("ErrorResponse") = errorResponseSchema
    if ctx.fastapi then schemas("HTTPValidationError") = validationErrorSchema
    for entity <- profiled.entities do
      ctx.entityDecls.get(entity.entityName).foreach: decl =>
        val decorated = decorateFields(entity, decl, ctx)
        val (createL, (readL, updateL)) =
          vowfox.ir.generated.VowfoxGenerated.buildEntitySchemas(entity.entityName, decorated)
        def model(lifted: schema_object): SchemaObject =
          val base = SchemaObjectAdapter.fromLifted(lifted)
          if !ctx.fastapi then base
          else
            base.copy(properties = base.properties.map(_.map: (key, schema) =>
              val field = entity.fields.find(_.columnName == key)
              key -> field.fold(schema)(f =>
                Schema.boundInteger(schema, EmitShared.integerRange(f.ormColumnType))
              )
            ))
        schemas(entity.createSchemaName) = model(createL)
        schemas(entity.readSchemaName) = model(readL)
        schemas(entity.updateSchemaName) = model(updateL)
    val declaredSchemes = svcSecurity(profiled.ir).map { decl =>
      ssdName(decl) -> userSecurityScheme(ssdKind(decl))
    }.toMap
    ComponentsObject(
      schemas = schemas.toMap,
      securitySchemes = Some(
        declaredSchemes + (
          "AdminBearer" -> SecuritySchemeObject(
            `type` = "http",
            scheme = Some("bearer"),
            description = Some(
              "Admin surface credential (ADMIN_TOKEN). With no token configured " +
                "on the service, /admin routes answer 404."
            )
          )
        )
      )
    )

  private def userSecurityScheme(kind: security_scheme_kind): SecuritySchemeObject = kind match
    case SsBearer(format) =>
      SecuritySchemeObject(`type` = "http", scheme = Some("bearer"), bearerFormat = format)
    case SsApiKey(location, paramName) =>
      SecuritySchemeObject(`type` = "apiKey", in_ = Some(location), name = Some(paramName))
    case SsBasic() =>
      SecuritySchemeObject(`type` = "http", scheme = Some("basic"))

  private def decorateFields(
      entity: ProfiledEntity,
      decl: entity_decl,
      ctx: BuildContext
  ): List[(String, (schema_object, Boolean))] =
    val irFields = entFields(decl)
    entity.fields.zipWithIndex.map: (profiledField, idx) =>
      val irField = irFields(idx)
      val (lifted, nullable) = vowfox.ir.generated.VowfoxGenerated.fieldToSchema(
        fldType(irField),
        fldDefault(irField),
        ctx.aliasAList,
        ctx.enumAList,
        ctx.entityNamesList
      )
      (profiledField.columnName, (lifted, nullable))

  private def validationErrorSchema: SchemaObject =
    val text     = SchemaObject(`type` = Some(List("string")))
    val segment  = SchemaObject(`type` = Some(List("string", "integer")))
    val location = SchemaObject(`type` = Some(List("array")), items = Some(segment))
    val item = SchemaObject(
      `type` = Some(List("object")),
      properties = Some(Map("loc" -> location, "msg" -> text, "type" -> text)),
      required = Some(List("loc", "msg", "type"))
    )
    val detail = SchemaObject(`type` = Some(List("array")), items = Some(item))
    SchemaObject(
      `type` = Some(List("object")),
      required = Some(List("detail")),
      properties = Some(Map("detail" -> detail))
    )

  private def errorResponseSchema: SchemaObject =
    SchemaObject(
      `type` = Some(List("object")),
      description = Some("Standard error response body"),
      required = Some(List("detail")),
      properties = Some(
        Map(
          "detail" -> SchemaObject(
            `type` = Some(List("string")),
            description = Some("Human-readable error description")
          )
        )
      )
    )

object Paths:

  def buildPaths(
      profiled: ProfiledService,
      ctx: BuildContext
  ): Map[String, PathItemObject] =
    val paths        = collection.mutable.LinkedHashMap.empty[String, PathItemObject]
    val entityByName = profiled.entities.map(e => e.entityName -> e).toMap
    for op <- profiled.operations do
      op.targetEntity.flatMap(entityByName.get).foreach: entity =>
        val operation = buildOperation(op, entity, ctx)
        val existing  = paths.getOrElse(op.endpoint.path, PathItemObject())
        paths(op.endpoint.path) = setMethod(existing, op.endpoint.method, operation)
        if op.asyncJob then
          paths(vowfox.convention.AsyncJobs.path(op.handlerName)) =
            PathItemObject(get = Some(pollOperation(op, entity)))
        if op.webhook then
          paths(vowfox.convention.Webhooks.path(op.handlerName)) = subscriptionRoutes(op)
    val scalarFields = ScalarOps.stateFields(profiled)
    for v <- ScalarOps.views(profiled) do
      val ep        = v.operation.endpoint
      val operation = buildScalarOperation(v, scalarFields)
      val existing  = paths.getOrElse(ep.path, PathItemObject())
      paths(ep.path) = setMethod(existing, ep.method, operation)
    paths("/health") = setMethod(
      paths.getOrElse("/health", PathItemObject()),
      GET(),
      healthOperation
    )
    paths("/ready") = setMethod(
      paths.getOrElse("/ready", PathItemObject()),
      GET(),
      readyOperation
    )
    paths("/metrics") = setMethod(
      paths.getOrElse("/metrics", PathItemObject()),
      GET(),
      metricsOperation
    )
    paths("/admin/reset") =
      PathItemObject(post = Some(adminResetOperation(profiled.operations.exists(_.webhook))))
    paths("/admin/state") = PathItemObject(get = Some(adminStateOperation))
    for e <- AdminModel.seedTargets(profiled.ir) do
      val snake = Naming.toSnakeCase(entName(e))
      paths(s"/admin/seed/$snake") = PathItemObject(post = Some(adminSeedOperation(snake, ctx)))
    paths.toMap

  private val AdminSecurity: Option[List[Map[String, List[String]]]] =
    Some(List(Map("AdminBearer" -> List.empty[String])))

  private val adminErrorContent: Option[Map[String, MediaTypeObject]] =
    Some(
      Map(
        "application/json" -> MediaTypeObject(
          SchemaObject(ref = Some("#/components/schemas/ErrorResponse"))
        )
      )
    )

  private def adminErrorResponses: Map[String, ResponseObject] = Map(
    "401" -> ResponseObject(
      description = "Missing or invalid admin credential",
      headers = Some(
        Map(
          "WWW-Authenticate" -> HeaderObject(
            description = Some("Bearer authentication challenge"),
            schema = SchemaObject(`type` = Some(List("string")))
          )
        )
      ),
      content = adminErrorContent
    ),
    "404" -> ResponseObject(
      description = "Admin surface disabled (no ADMIN_TOKEN configured on the service)",
      headers = None,
      content = adminErrorContent
    )
  )

  private def looseObjectSchema: SchemaObject =
    SchemaObject(`type` = Some(List("object")), additionalProperties = Some(SOBBool(true)))

  private def adminResetOperation(hasWebhooks: Boolean): OperationObject =
    OperationObject(
      operationId = "admin_reset",
      summary = Some("Re-initialize service state"),
      description = Some(
        "Deletes all entity rows and restores scalar state fields to their " +
          "invariant-derived seeds." + (if hasWebhooks then
                                          " Clears webhook subscriptions and delivery history."
                                        else "")
      ),
      tags = List("admin"),
      parameters = None,
      requestBody = None,
      responses = Map(
        "204" -> ResponseObject(
          description = "State re-initialized",
          headers = None,
          content = None
        )
      ) ++ adminErrorResponses,
      security = AdminSecurity
    )

  private def adminStateOperation: OperationObject =
    OperationObject(
      operationId = "admin_state",
      summary = Some("Export spec-level state"),
      description = Some(
        "Returns the service state projected onto the spec's state fields."
      ),
      tags = List("admin"),
      parameters = None,
      requestBody = None,
      responses = Map(
        "200" -> ResponseObject(
          description = "State projection",
          headers = None,
          content = Some(Map("application/json" -> MediaTypeObject(looseObjectSchema)))
        )
      ) ++ adminErrorResponses,
      security = AdminSecurity
    )

  private def adminSeedOperation(entitySnake: String, ctx: BuildContext): OperationObject =
    OperationObject(
      operationId = s"admin_seed_$entitySnake",
      summary = Some(s"Import a $entitySnake row"),
      description = Some(
        "Inserts a row directly, bypassing operation preconditions, so " +
          "arbitrary states (e.g. mid-transition) can be constructed."
      ),
      tags = List("admin"),
      parameters = None,
      requestBody = Some(
        RequestBodyObject(
          required = true,
          description = None,
          content = Map("application/json" -> MediaTypeObject(looseObjectSchema))
        )
      ),
      responses = Map(
        "201" -> ResponseObject(
          description = "Row inserted; returns the primary key",
          headers = None,
          content = Some(Map("application/json" -> MediaTypeObject(looseObjectSchema)))
        )
      ) ++ adminErrorResponses ++ (if ctx.fastapi then bodyErrors(ctx)
                                   else Map.empty[String, ResponseObject]),
      security = AdminSecurity
    )

  private def healthOperation: OperationObject =
    OperationObject(
      operationId = "infra_health_check",
      summary = Some("Health check"),
      description = Some("Returns 200 if the service is running."),
      tags = List("infrastructure"),
      parameters = None,
      requestBody = None,
      responses = Map(
        "200" -> ResponseObject(
          description = "Service is healthy",
          headers = None,
          content = Some(Map("application/json" -> MediaTypeObject(SchemaObject(
            `type` = Some(List("object")),
            required = Some(List("status")),
            properties = Some(Map(
              "status" -> SchemaObject(
                `type` = Some(List("string")),
                enum_ = Some(List("ok"))
              )
            ))
          ))))
        )
      )
    )

  private def statusOnlySchema(value: String): SchemaObject =
    SchemaObject(
      `type` = Some(List("object")),
      required = Some(List("status")),
      properties = Some(Map(
        "status" -> SchemaObject(
          `type` = Some(List("string")),
          enum_ = Some(List(value))
        )
      ))
    )

  private def readyOperation: OperationObject =
    OperationObject(
      operationId = "infra_readiness_check",
      summary = Some("Readiness check"),
      description = Some("Returns 200 when the database answers a probe query, 503 otherwise."),
      tags = List("infrastructure"),
      parameters = None,
      requestBody = None,
      responses = Map(
        "200" -> ResponseObject(
          description = "Service is ready",
          headers = None,
          content = Some(Map("application/json" -> MediaTypeObject(statusOnlySchema("ready"))))
        ),
        "503" -> ResponseObject(
          description = "Database is unreachable",
          headers = None,
          content =
            Some(Map("application/json" -> MediaTypeObject(statusOnlySchema("unavailable"))))
        )
      )
    )

  private def metricsOperation: OperationObject =
    OperationObject(
      operationId = "infra_metrics",
      summary = Some("Prometheus metrics"),
      description = Some("Prometheus text exposition format."),
      tags = List("infrastructure"),
      parameters = None,
      requestBody = None,
      responses = Map(
        "200" -> ResponseObject(
          description = "Current metric values",
          headers = None,
          content = Some(Map("text/plain" -> MediaTypeObject(SchemaObject(
            `type` = Some(List("string"))
          ))))
        )
      )
    )

  private def setMethod(
      item: PathItemObject,
      method: http_method,
      op: OperationObject
  ): PathItemObject = method match
    case _: GET    => item.copy(get = Some(op))
    case _: POST   => item.copy(post = Some(op))
    case _: PUT    => item.copy(put = Some(op))
    case _: PATCH  => item.copy(patch = Some(op))
    case _: DELETE => item.copy(delete = Some(op))

  private given CanEqual[route_kind, route_kind] = CanEqual.derived

  private def buildOperation(
      op: ProfiledOperation,
      entity: ProfiledEntity,
      ctx: BuildContext
  ): OperationObject =
    val routeKind = OperationContext.from(op, entity).initialRouteKind
    val keyHeader = Option.when(op.idempotencyKey || op.asyncJob)(ParameterObject(
      "Idempotency-Key",
      "header",
      op.asyncJob,
      Some(if op.asyncJob then "Replay a submission within this operation and JWT subject."
      else "Retry the same request for up to 24 hours within this operation and JWT subject."),
      SchemaObject(
        `type` = Some(List("string")),
        minLength = Some(1),
        maxLength = Some(128),
        pattern = Some("^[!-~]+$")
      )
    ))
    val baseParams    = buildParameters(op, entity, ctx) ++ keyHeader
    val declaredNames = baseParams.map(_.name).toSet
    val parameters =
      baseParams ++ paginationParameters(routeKind).filterNot(p => declaredNames.contains(p.name))
    val requestBody = buildRequestBody(op, entity, routeKind, ctx)
    val responses   = buildResponses(op, entity, routeKind, ctx)
    OperationObject(
      operationId = op.handlerName,
      summary = Some(op.operationName),
      description = None,
      tags = List(Naming.toSnakeCase(entity.entityName)),
      parameters = if parameters.nonEmpty then Some(parameters) else None,
      requestBody = requestBody,
      responses = responses,
      security = operationSecurity(op)
    )

  // one single-entry map per scheme name = OR-alternatives (OpenAPI security
  // array); requiresAuth is empty for public operations, emitting no field
  private def subscriptionRoutes(op: ProfiledOperation): PathItemObject =
    def endpoint(action: String): OperationObject =
      OperationObject(
        operationId = s"webhook.$action.${op.handlerName}",
        summary = Some(s"${action.capitalize} to ${op.operationName} events"),
        description =
          Some("Applies to the authenticated caller and the deployment's configured receiver."),
        tags = List("subscriptions"),
        parameters = None,
        requestBody = None,
        responses = Map(
          "204" -> ResponseObject("Subscription updated", None, None),
          "401" -> errorResponseRef("Missing or invalid identity")
        ),
        security = operationSecurity(op)
      )
    PathItemObject(put = Some(endpoint("subscribe")), delete = Some(endpoint("unsubscribe")))

  private def operationSecurity(
      op: ProfiledOperation
  ): Option[List[Map[String, List[String]]]] =
    if op.requiresAuth.isEmpty then None
    else Some(op.requiresAuth.map(n => Map(n -> List.empty[String])))

  private def buildParameters(
      op: ProfiledOperation,
      entity: ProfiledEntity,
      ctx: BuildContext
  ): List[ParameterObject] =
    op.endpoint.pathParams.zipWithIndex.map { case (p, index) =>
      val param = paramObject(p, "path", ctx)
      if ctx.fastapi then
        param.copy(schema =
          Schema.boundInteger(param.schema, EmitShared.pathIntegerRange(entity, p.name, index == 0))
        )
      else param
    } ++
      op.endpoint.queryParams.map(p => paramObject(p, "query", ctx))

  // Values outside the bounds are clamped (not rejected) by the handler, so the schema
  // advertises a plain integer rather than min/max validation constraints it would not enforce.
  private def paginationParameters(routeKind: route_kind): List[ParameterObject] =
    routeKind match
      case _: RkList =>
        List(
          ParameterObject(
            name = "limit",
            in = "query",
            required = false,
            description = Some(
              s"Number of items to return; default ${Pagination.defaultLimit}, " +
                s"clamped to [${Pagination.minLimit}, ${Pagination.maxLimit}]."
            ),
            schema = SchemaObject(`type` = Some(List("integer")), format = Some("int32"))
          ),
          ParameterObject(
            name = "offset",
            in = "query",
            required = false,
            description = Some(
              s"Number of items to skip; default ${Pagination.defaultOffset}, " +
                "negative values are treated as 0."
            ),
            schema = SchemaObject(`type` = Some(List("integer")), format = Some("int32"))
          )
        )
      case _ => Nil

  private def paramObject(p: ParamSpec, location: String, ctx: BuildContext): ParameterObject =
    val fs = Schema.fieldToSchema(p match { case ParamSpec(_, t, _) => t }, None, ctx)
    ParameterObject(
      name = p match { case ParamSpec(n, _, _) => n },
      in = location,
      required = if location == "path" then true else p.required,
      description = None,
      schema = if fs.nullable then Schema.makeNullable(fs.schema) else fs.schema
    )

  private def buildRequestBody(
      op: ProfiledOperation,
      entity: ProfiledEntity,
      routeKind: route_kind,
      ctx: BuildContext
  ): Option[RequestBodyObject] =
    val isCreate = routeKind match
      case _: RkCreate => true
      case _           => false
    val isGetOrDelete = op.endpoint.method match
      case _: GET | _: DELETE => true
      case _                  => false
    val isKindCreate = op.kind match
      case _: Create => true
      case _         => false
    val isKindReplaceOrPartialUpdate = op.kind match
      case _: Replace | _: PartialUpdate => true
      case _                             => false
    if isGetOrDelete then None
    else if op.endpoint.bodyParams.isEmpty && !(op.idempotencyKey && isCreate) then None
    else if op.uploads.nonEmpty then
      inlineBodySchema(op, ctx).map(schema => multipartBody(op, schema))
    else if isCreate || isKindCreate then
      Some(componentBody(entity.createSchemaName))
    else if isKindReplaceOrPartialUpdate then
      Some(componentBody(entity.updateSchemaName))
    else
      inlineBodySchema(op, ctx).map: inline =>
        RequestBodyObject(
          required = true,
          description = None,
          content = Map("application/json" -> MediaTypeObject(inline))
        )

  private def multipartBody(op: ProfiledOperation, schema: SchemaObject): RequestBodyObject =
    val file = SchemaObject(
      `type` = Some(List("string")),
      format = Some("binary"),
      description = Some("At most 1 MiB per file")
    )
    val files = op.uploads.map: binding =>
      val part = if binding.cardinality == "many" then
        SchemaObject(
          `type` = Some(List("array")),
          items = Some(file),
          minItems = Some(1),
          maxItems = Some(4)
        )
      else file
      binding.field -> part
    val encoding = op.uploads.map(b => b.field -> EncodingObject(b.media)).toMap
    val optional = op.uploads.filter(_.cardinality == "optional").map(_.field).toSet
    val required = op.endpoint.bodyParams.map(_.name).filterNot(optional)
    val body = schema.copy(
      properties = schema.properties.map(_ ++ files),
      required = Option.when(required.nonEmpty)(required),
      additionalProperties = Some(SOBBool(false))
    )
    RequestBodyObject(
      true,
      Some("At most 8 MiB including multipart framing"),
      Map("multipart/form-data" -> MediaTypeObject(body, Some(encoding)))
    )

  private def componentBody(schemaName: String): RequestBodyObject =
    RequestBodyObject(
      required = true,
      description = None,
      content = Map("application/json" -> MediaTypeObject(
        SchemaObject(ref = Some(s"#/components/schemas/$schemaName"))
      ))
    )

  private def inlineBodySchema(
      op: ProfiledOperation,
      ctx: BuildContext
  ): Option[SchemaObject] =
    val params = op.endpoint.bodyParams
    if params.isEmpty then None
    else
      val properties = collection.mutable.LinkedHashMap.empty[String, SchemaObject]
      val required   = List.newBuilder[String]
      for p <- params do
        val fs        = Schema.fieldToSchema(p match { case ParamSpec(_, t, _) => t }, None, ctx)
        val bodyField = op.requestBodyFields.find(_.fieldName == p.name).filter(_ => ctx.fastapi)
        val schema = bodyField.fold(fs.schema)(f =>
          Schema.boundInteger(fs.schema, EmitShared.integerRange(f.ormColumnType))
        )
        properties(p.name) = if fs.nullable then Schema.makeNullable(schema) else schema
        if p.required then required += (p match { case ParamSpec(n, _, _) => n })
      val req = required.result()
      Some(SchemaObject(
        `type` = Some(List("object")),
        properties = Some(properties.toMap),
        required = if req.nonEmpty then Some(req) else None
      ))

  private def bodyErrors(ctx: BuildContext): Map[String, ResponseObject] =
    Map("422" -> validationError(ctx)) ++
      Option.when(ctx.fastapi)(
        "400" -> errorResponseRef("Unable to decode the request body (e.g. invalid UTF-8)")
      )

  private def validationError(ctx: BuildContext): ResponseObject =
    if ctx.fastapi then
      jsonResponse(
        "Validation error",
        SchemaObject(ref = Some("#/components/schemas/HTTPValidationError"))
      )
    else errorResponseRef("Validation error")

  private def buildResponses(
      op: ProfiledOperation,
      entity: ProfiledEntity,
      routeKind: route_kind,
      ctx: BuildContext
  ): Map[String, ResponseObject] =
    val status    = op.endpoint.successStatus.toString
    val success   = buildSuccessResponse(op, entity, routeKind)
    val responses = collection.mutable.LinkedHashMap.empty[String, ResponseObject]
    if op.asyncJob then responses("202") = acceptedJob
    else responses(status) = success
    if op.uploads.nonEmpty then
      responses("400") = errorResponseRef("Invalid multipart body")
      responses("413") = errorResponseRef("Upload too large")
      responses("415") = errorResponseRef("Unsupported media type")
    if op.webhook then responses("401") = errorResponseRef("Missing or invalid identity")
    if op.idempotencyKey || op.asyncJob then
      responses("400") = errorResponseRef("Duplicate Idempotency-Key")
      responses("401") = errorResponseRef("Missing or invalid caller identity")
      responses("409") = errorResponseRef("Key reused with different input")

    val hasPathParam = op.endpoint.pathParams.nonEmpty
    val isKindNeeds404 = op.kind match
      case _: Read | _: Deletea | _: Replace | _: PartialUpdate | _: Transition | _: CreateChild =>
        true
      case _ => false
    val needs404 = hasPathParam && isKindNeeds404
    val guards   = op.endpoint.guards
    if (needs404 && op.dafnyMethod.isEmpty) || guards.requiresKey then
      responses(guards.missing.toString) = errorResponseRef("Resource not found")

    val acceptsInput = op.endpoint.bodyParams.nonEmpty ||
      op.endpoint.queryParams.nonEmpty || op.endpoint.pathParams.nonEmpty
    if op.endpoint.bodyParams.nonEmpty then responses ++= bodyErrors(ctx)
    else if acceptsInput then responses("422") = validationError(ctx)
    if op.dafnyMethod.nonEmpty then
      responses(guards.conflict.toString) = errorResponseRef("Precondition failed")

    responses.toMap

  private def jobIdSchema: SchemaObject =
    SchemaObject(`type` = Some(List("string")), format = Some("uuid"))

  private def acceptedJob: ResponseObject =
    val body = SchemaObject(
      `type` = Some(List("object")),
      required = Some(List("job_id")),
      properties = Some(Map("job_id" -> jobIdSchema))
    )
    val location = HeaderObject(
      Some("Relative polling URI"),
      SchemaObject(`type` = Some(List("string")), format = Some("uri-reference"))
    )
    jsonResponse("Accepted for processing", body).copy(headers = Some(Map("Location" -> location)))

  private def pollOperation(op: ProfiledOperation, entity: ProfiledEntity): OperationObject =
    val status = SchemaObject(
      `type` = Some(List("string")),
      enum_ = Some(List("pending", "succeeded", "failed"))
    )
    val result = SchemaObject(anyOf =
      Some(List(
        SchemaObject(ref = Some(s"#/components/schemas/${entity.readSchemaName}")),
        SchemaObject(`type` = Some(List("null")))
      ))
    )
    val body = SchemaObject(
      `type` = Some(List("object")),
      required = Some(List("job_id", "status")),
      properties = Some(Map("job_id" -> jobIdSchema, "status" -> status, "result" -> result))
    )
    OperationObject(
      operationId = s"poll_${op.handlerName}",
      summary = Some(s"Poll ${op.operationName}"),
      description = Some(
        "A successful result reflects the committed write. Pending and failed jobs have no result."
      ),
      tags = List(Naming.toSnakeCase(entity.entityName)),
      parameters = Some(List(ParameterObject("job_id", "path", true, None, jobIdSchema))),
      requestBody = None,
      responses = Map(
        "200" -> jsonResponse("Current job state", body),
        "401" -> errorResponseRef("Missing or invalid identity"),
        "404" -> errorResponseRef("Job not found")
      ),
      security = operationSecurity(op)
    )

  private def buildSuccessResponse(
      op: ProfiledOperation,
      entity: ProfiledEntity,
      routeKind: route_kind
  ): ResponseObject =
    val status = op.endpoint.successStatus
    if status == 204 || (op.idempotencyKey && (routeKind match {
        case _: RkDelete => true; case _ => false
      }))
    then ResponseObject("No content", None, None)
    else if status >= 300 && status < 400 then
      ResponseObject(
        description = "Redirect",
        headers = Some(Map(
          "Location" -> HeaderObject(
            description = Some("Target URL"),
            schema = SchemaObject(`type` = Some(List("string")), format = Some("uri"))
          )
        )),
        content = None
      )
    else
      routeKind match
        case _: RkList =>
          jsonResponse(
            "Successful response",
            SchemaObject(
              `type` = Some(List("array")),
              items =
                Some(SchemaObject(ref = Some(s"#/components/schemas/${entity.readSchemaName}")))
            )
          )
        case _: RkCreate =>
          jsonResponse(
            "Successful response",
            SchemaObject(ref = Some(s"#/components/schemas/${entity.readSchemaName}"))
          )
        case _: RkRead =>
          jsonResponse(
            "Successful response",
            SchemaObject(ref = Some(s"#/components/schemas/${entity.readSchemaName}"))
          )
        case _ =>
          val isReplaceOrPartial = op.kind match
            case _: Replace | _: PartialUpdate => true
            case _                             => false
          if isReplaceOrPartial then
            jsonResponse(
              "Successful response",
              SchemaObject(ref = Some(s"#/components/schemas/${entity.readSchemaName}"))
            )
          else ResponseObject("Successful response", None, None)

  private def buildScalarOperation(
      v: ScalarOpView,
      fields: List[ScalarStateFieldView]
  ): OperationObject =
    val stateSchema = SchemaObject(
      `type` = Some(List("object")),
      required = Some(fields.map(_.specName)),
      properties = Some(
        fields.map(f => f.specName -> SchemaObject(`type` = Some(List("integer")))).toMap
      )
    )
    val ok = Map(
      v.operation.endpoint.successStatus.toString ->
        jsonResponse("Successful response", stateSchema)
    )
    val conflict =
      if v.guards.nonEmpty then
        Map(
          v.operation.endpoint.guards.conflict.toString -> errorResponseRef("Precondition failed")
        )
      else Map.empty[String, ResponseObject]
    OperationObject(
      operationId = v.operation.handlerName,
      summary = Some(v.operation.operationName),
      description = None,
      tags = List("state"),
      parameters = None,
      requestBody = None,
      responses = ok ++ conflict,
      security = operationSecurity(v.operation)
    )

  private def jsonResponse(description: String, schema: SchemaObject): ResponseObject =
    ResponseObject(
      description,
      headers = None,
      content = Some(Map("application/json" -> MediaTypeObject(schema)))
    )

  private def errorResponseRef(description: String): ResponseObject =
    ResponseObject(
      description,
      headers = None,
      content = Some(Map("application/json" -> MediaTypeObject(
        SchemaObject(ref = Some("#/components/schemas/ErrorResponse"))
      )))
    )

@SuppressWarnings(Array("org.wartremover.warts.Null"))
object OpenApi extends JavaValues:

  def buildOpenApiDocument(profiled: ProfiledService): OpenApiDocument =
    val idx = profiled.ir.idx
    val ctx = BuildContext(
      aliasMap = idx.aliasByName,
      enumMap = idx.enumByName,
      entityDecls = idx.entityByName,
      aliasAList = idx.aliasAList,
      enumAList = idx.enumAList,
      entityNamesList = idx.entityNamesList,
      fastapi = profiled.profile.framework == "fastapi"
    )

    OpenApiDocument(
      openapi = "3.1.0",
      info = InfoObject(
        title = svcName(profiled.ir),
        version = "0.1.0",
        description = Some(s"API for ${svcName(profiled.ir)}. Generated from formal specification.")
      ),
      servers = List(
        ServerObject(s"http://localhost:${profiled.profile.httpPort}", Some("Local development"))
      ),
      paths = Paths.buildPaths(profiled, ctx),
      components = Components.buildComponents(profiled, ctx),
      tags = buildTags(profiled),
      xInvariant = buildXInvariant(profiled),
      xTemporal = buildXTemporal(profiled),
      webhooks = buildWebhooks(profiled)
    )

  private def buildWebhooks(profiled: ProfiledService): Option[Map[String, PathItemObject]] =
    val signals = profiled.operations.filter(_.webhook).map: op =>
      val name = s"${op.operationName}.succeeded"
      val text = SchemaObject(`type` = Some(List("string")))
      val data = SchemaObject(
        `type` = Some(List("object")),
        required = Some(List("id")),
        properties =
          Some(Map("id" -> SchemaObject(`type` = Some(List("integer")), format = Some("int64"))))
      )
      val body = SchemaObject(
        `type` = Some(List("object")),
        required = Some(List("event_id", "type", "data")),
        properties = Some(Map(
          "event_id" -> text.copy(format = Some("uuid")),
          "type"     -> text.copy(enum_ = Some(List(name))),
          "data"     -> data
        ))
      )
      val headers = List("webhook-id", "webhook-timestamp", "webhook-signature").map(n =>
        ParameterObject(n, "header", true, None, text)
      )
      val notification = OperationObject(
        operationId = s"webhook.receive.${op.handlerName}",
        summary = Some(name),
        description = Some("Signed delivery after commit. Deduplicate using webhook-id."),
        tags = List("webhooks"),
        parameters = Some(headers),
        requestBody =
          Some(RequestBodyObject(true, None, Map("application/json" -> MediaTypeObject(body)))),
        responses = Map("2XX" -> ResponseObject("Accepted", None, None)),
        security = None
      )
      name -> PathItemObject(post = Some(notification))
    Option.when(signals.nonEmpty)(signals.toMap)

  private def buildXInvariant(profiled: ProfiledService): Option[Map[String, String]] =
    val pairs = svcInvariants(profiled.ir).zipWithIndex.map:
      case (inv, idx) =>
        val name = invName(inv).getOrElse(anonInvariantName(Nata(BigInt(idx))))
        name -> prettyOneLine(invBody(inv))
    toStableListMap(disambiguateKeys(pairs))

  private def buildXTemporal(profiled: ProfiledService): Option[Map[String, TemporalAnnotation]] =
    val pairs = svcTemporals(profiled.ir).flatMap: t =>
      tmpBody(t) match
        case TbAlways(arg) => Some(tmpName(t) -> TemporalAnnotation("always", prettyOneLine(arg)))
        case TbEventually(arg) =>
          Some(tmpName(t) -> TemporalAnnotation("eventually", prettyOneLine(arg)))
        case TbFairness(arg) =>
          Some(tmpName(t) -> TemporalAnnotation("fairness", prettyOneLine(arg)))
        case TbInvalid(_) => None
    toStableListMap(disambiguateKeys(pairs))

  // ListMap preserves insertion order; the lifted disambiguateKeys already
  // returns a collision-free ordered list. Empty → None so the absent x-key
  // is omitted from the emitted YAML.
  private def toStableListMap[V](pairs: List[(String, V)]): Option[Map[String, V]] =
    if pairs.isEmpty then None
    else Some(scala.collection.immutable.ListMap.from(pairs))

  private def prettyOneLine(e: expr): String =
    PrettyPrint.expr(e).replace("\n", " ").replace("\r", " ").trim

  private def buildTags(profiled: ProfiledService): List[TagObject] =
    profiled.entities.map: e =>
      TagObject(Naming.toSnakeCase(e.entityName), Some(s"${e.entityName} operations"))
    :+ TagObject("infrastructure", Some("Health and metrics endpoints"))
      :+ TagObject("admin", Some("Bearer-guarded admin surface (state export / seed / reset)"))

  def serialize(doc: OpenApiDocument): String =
    val yaml = new org.yaml.snakeyaml.Yaml(customRepresenter, dumperOptions)
    yaml.dump(toJava(doc).orNull)

  private def dumperOptions: org.yaml.snakeyaml.DumperOptions =
    val opts = new org.yaml.snakeyaml.DumperOptions
    opts.setDefaultFlowStyle(org.yaml.snakeyaml.DumperOptions.FlowStyle.BLOCK)
    opts.setIndent(2)
    opts.setWidth(100)
    opts

  private def customRepresenter: org.yaml.snakeyaml.representer.Representer =
    new org.yaml.snakeyaml.representer.Representer(dumperOptions)

  override protected def productValue(value: Product): Option[AnyRef] = value match
    case SOBSchema(schema) => toJava(schema)
    case SOBBool(flag)     => Some(java.lang.Boolean.valueOf(flag))
    case other             => super.productValue(other)

  override protected def productKey(key: String): Option[String] =
    Option.unless(key == "includeNullInEnum")(mapKeyName(key))

  // Map internal Scala identifiers to proper OpenAPI YAML keys
  private def mapKeyName(scalaKey: String): String = scalaKey match
    case "enum_"      => "enum"
    case "in_"        => "in"
    case "ref"        => "$ref"
    case "type"       => "type"
    case "xInvariant" => "x-invariant"
    case "xTemporal"  => "x-temporal"
    case other        => other
