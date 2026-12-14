package vowfox.codegen

import vowfox.convention.UploadBinding
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledOperation
import vowfox.profile.ProfiledService

object UploadSupport:
  private def text(t: type_expr): Option[String] = t match
    case NamedTypeF(n @ ("String" | "Int" | "Bool"), _) => Some(n)
    case _                                              => None

  private def compatible(op: ProfiledOperation, entity: entity_decl): Boolean =
    val inputs  = op.endpoint.bodyParams.map(p => p.name -> p.typeExpr).toMap
    val uploads = op.uploads.map(b => b.field -> b.cardinality).toMap
    entFields(entity).forall: f =>
      val name = fldName(f)
      val t    = fldType(f)
      name != "id" && !isSensitiveField(name) && fldDefault(f).isEmpty &&
      inputs.get(name).exists: input =>
        uploads.get(name) match
          case Some(kind) => UploadBinding.shape(t).contains(kind)
          case None       => text(t).exists(n => text(input).contains(n))

  private def direct(service: ProfiledService, op: ProfiledOperation): Boolean =
    op.targetEntity.exists: name =>
      service.entities.find(_.entityName == name).exists: entity =>
        val post = op.endpoint.method match
          case _: POST => true
          case _       => false
        val simple = post && Set(200, 201)(op.endpoint.successStatus) &&
          op.uploads.exists(_.cardinality != "optional") &&
          !op.webhook && !op.asyncJob && !op.idempotencyKey && op.dafnyMethod.isEmpty &&
          op.endpoint.pathParams.isEmpty && op.endpoint.queryParams.isEmpty &&
          svcOperations(service.ir).exists(o =>
            operName(o) == op.operationName && operRequires(o).isEmpty
          )
        simple && OperationContext.from(op, entity).matchesEntityCreateShape &&
        svcEntities(service.ir).exists(e => entName(e) == name && compatible(op, e))

  def unsupported(service: ProfiledService): Option[String] =
    val target  = service.profile
    val enabled = service.operations.filter(_.uploads.nonEmpty)
    if enabled.isEmpty then None
    else if target.language != "python" || !Set("sqlite", "postgres")(target.database) then
      Some("upload requires FastAPI with SQLite or PostgreSQL")
    else
      enabled.collectFirst:
        case op if !direct(service, op) =>
          s"${op.operationName}.upload needs a direct unkeyed POST (200 or 201) with generated id, at least one required upload, matching upload fields and required String, Int or Bool fields"
