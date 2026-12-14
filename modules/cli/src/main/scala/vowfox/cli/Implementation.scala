package vowfox.cli

import vowfox.codegen.OperationContext
import vowfox.codegen.ScalarOps
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.profile.ProfiledService

private[cli] enum Implementation(val label: String, val complete: Boolean) derives CanEqual:
  case Direct               extends Implementation("direct", true)
  case Verified             extends Implementation("verified", true)
  case Skeleton             extends Implementation("skeleton", false)
  case Stub(reason: String) extends Implementation("stub", false)

private[cli] object Implementation:
  // All three service templates implement the same four effective entity
  // routes. In particular a POST with a custom body can fall back to RkOther.
  def direct(service: ProfiledService): Set[String] =
    val entities = service.entities.map(e => e.entityName -> e).toMap
    val crud = service.operations.filter: op =>
      op.targetEntity.flatMap(entities.get).exists: ent =>
        OperationContext.from(op, ent).routeKind match
          case _: RkCreate | _: RkRead | _: RkDelete | _: RkList => true
          case _                                                 => false
    crud.map(_.operationName).toSet ++ ScalarOps.views(service).map(_.operation.operationName)

  def report(
      service: ProfiledService,
      routed: Set[String],
      skeletons: Set[String],
      unavailable: Map[String, String]
  ): List[(String, Implementation)] =
    val builtIn = direct(service)
    val bound   = service.operations.filter(_.dafnyMethod.nonEmpty).map(_.operationName).toSet
    svcOperations(service.ir).map: op =>
      val name = operName(op)
      val outcome =
        if routed(name) then
          if skeletons(name) then Skeleton else Verified
        else if builtIn(name) then Direct
        else if bound(name) then Stub("target cannot bind this method signature or state")
        else Stub(unavailable.getOrElse(name, "no direct handler or supported target binding"))
      name -> outcome

  def logReport(rows: List[(String, Implementation)], log: Logger): Unit =
    rows.foreach: (name, kind) =>
      val reason = kind match
        case Stub(why) => s" ($why)"
        case Skeleton  => " (unverified placeholder, halts on invocation)"
        case _         => ""
      val line = s"$name: ${kind.label}$reason"
      if kind.complete then log.info(line) else log.warn(line)
