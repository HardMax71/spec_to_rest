package vowfox.codegen

import vowfox.codegen.migration.Dialect
import vowfox.codegen.migration.DialectView
import vowfox.convention.EndpointSpec
import vowfox.ir.generated.VowfoxGenerated.database_schema
import vowfox.ir.generated.VowfoxGenerated.svcName
import vowfox.profile.DependencySpec
import vowfox.profile.ProfiledEntity
import vowfox.profile.ProfiledOperation

final case class TypeMappingEntry(
    specType: String,
    domain: String,
    validation: String,
    ormColumn: String
)

final case class RenderProfile(
    name: String,
    displayName: String,
    language: String,
    framework: String,
    database: String,
    orm: String,
    migrationTool: String,
    validation: String,
    packageManager: String,
    httpServer: String,
    dbDriver: String,
    async: Boolean,
    pythonVersion: String,
    directories: List[String],
    typeMap: List[TypeMappingEntry],
    dependencies: List[DependencySpec],
    devDependencies: List[DependencySpec]
)

final case class ServiceNames(name: String, snakeName: String, kebabName: String)

// The pinned GitHub Action SHAs (and the zizmor version) the generated ci.yml
// workflows reference. One place to bump; before this existed the python and
// go/ts templates had drifted to different checkout pins (v6.0.3 vs v4.2.2).
final case class ActionPins(
    checkout: String,
    setupUv: String,
    setupPython: String,
    setupGo: String,
    setupNode: String,
    uploadArtifact: String,
    zizmor: String
)

object ActionPins:
  val Current: ActionPins = ActionPins(
    checkout = "3d3c42e5aac5ba805825da76410c181273ba90b1 # v7.0.1",
    setupUv = "bec219d24cd3e171d82865faccec33120bb574f4 # v10.1.0",
    setupPython = "5fda3b95a4ea91299a34e894583c3862153e4b97 # v7.0.0",
    setupGo = "b7ad1dad31e06c5925ef5d2fc7ad053ef454303e # v7.0.0",
    setupNode = "820762786026740c76f36085b0efc47a31fe5020 # v7.0.0",
    uploadArtifact = "043fb46d1a93c77aae656e7c1c64a875d1fc6a0a # v7.0.1",
    zizmor = "1.25.2"
  )

final case class RenderContext(
    service: ServiceNames,
    profile: RenderProfile,
    entities: List[ProfiledEntity],
    operations: List[ProfiledOperation],
    endpoints: List[EndpointSpec],
    schema: database_schema,
    db: DialectView,
    dafnyKernel: Option[DafnyKernel] = None,
    scalarStateFields: List[ScalarStateFieldView] = Nil,
    hasScalarOps: Boolean = false,
    routerImport: String = "admin",
    authSettingLines: List[String] = Nil,
    hasJobs: Boolean = false,
    hasWebhooks: Boolean = false,
    workerContexts: List[String] = Nil,
    needsJwt: Boolean = false,
    needsUploads: Boolean = false,
    pins: ActionPins = ActionPins.Current
)

final case class RenderResult(fileName: String, content: String)

final case class TemplateSource(name: String, content: String)

object RenderContext:
  private[codegen] def templateFields(
      ctx: RenderContext,
      currentEntity: Option[?]
  ): Map[String, Any] =
    val base = Map[String, Any](
      "profile"           -> ctx.profile,
      "scalarStateFields" -> ctx.scalarStateFields,
      "hasScalarOps"      -> ctx.hasScalarOps,
      "needsUploads"      -> ctx.needsUploads,
      "hasJobs"           -> ctx.hasJobs,
      "hasWebhooks"       -> ctx.hasWebhooks,
      "needsJwt"          -> ctx.needsJwt,
      "pagination"        -> Pagination.view,
      "pins"              -> ctx.pins
    )
    currentEntity match
      case Some(entity) => base ++ Map("entity" -> entity, "entityCtx" -> entity)
      case None         => base

  import vowfox.ir.Naming
  import vowfox.profile.{DeploymentProfile, ProfiledService, TypeMapping}

  def buildRenderContext(
      profiled: ProfiledService,
      dafnyKernel: Option[DafnyKernel] = None
  ): RenderContext =
    val jobs  = profiled.operations.exists(_.asyncJob)
    val hooks = profiled.operations.exists(_.webhook)
    RenderContext(
      service = ServiceNames(
        name = svcName(profiled.ir),
        snakeName = Naming.toSnakeCase(svcName(profiled.ir)),
        kebabName = Naming.toKebabCase(svcName(profiled.ir))
      ),
      profile = convertProfile(profiled.profile),
      entities = profiled.entities,
      operations = profiled.operations,
      endpoints = profiled.endpoints,
      schema = profiled.schema,
      db = Dialect
        .forDatabase(profiled.profile.database)
        .deployment(Naming.toSnakeCase(svcName(profiled.ir))),
      dafnyKernel = dafnyKernel,
      scalarStateFields = ScalarOps.stateFields(profiled),
      hasScalarOps = ScalarOps.views(profiled).nonEmpty,
      routerImport = {
        val modules =
          "admin" ::
            profiled.entities.map(e => Naming.toSnakeCase(Naming.pluralize(e.entityName))) :::
            (if ScalarOps.views(profiled).nonEmpty then List("state_ops") else Nil)
        modules.sorted.mkString(", ")
      },
      authSettingLines = vowfox.codegen.python.SecurityPython.settingLines(profiled.ir),
      needsUploads = profiled.operations.exists(_.uploads.nonEmpty),
      hasJobs = jobs,
      hasWebhooks = hooks,
      workerContexts =
        List(Option.when(jobs)("worker()"), Option.when(hooks)("deliveries()")).flatten,
      needsJwt = AuthSchemes.needsJwt(profiled.ir)
    )

  private def convertProfile(profile: DeploymentProfile): RenderProfile =
    RenderProfile(
      name = profile.name,
      displayName = profile.displayName,
      language = profile.language,
      framework = profile.framework,
      database = profile.database,
      orm = profile.orm,
      migrationTool = profile.migrationTool,
      validation = profile.validation,
      packageManager = profile.packageManager,
      httpServer = profile.httpServer,
      dbDriver = profile.dbDriver,
      async = profile.async,
      pythonVersion = profile.pythonVersion,
      directories = profile.directories,
      typeMap = convertTypeMap(profile.typeMap),
      dependencies = profile.dependencies,
      devDependencies = profile.devDependencies
    )

  private def convertTypeMap(tm: Map[String, TypeMapping]): List[TypeMappingEntry] =
    tm.toList.map: (specType, m) =>
      TypeMappingEntry(specType, m.domain, m.validation, m.ormColumn)
