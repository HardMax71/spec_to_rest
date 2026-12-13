package vowfox.codegen

import vowfox.convention.RelationStorage
import vowfox.ir.generated.VowfoxGenerated.database_schema
import vowfox.profile.ProfiledService

final case class EmittedFile(path: String, content: String, preserve: Boolean = false)

final case class EmitOptions(
    createdDate: Option[String] = None,
    revision: Option[String] = None,
    dafnyKernel: Option[DafnyKernel] = None,
    previousSnapshot: Option[database_schema] = None,
    existingRevisions: List[String] = Nil,
    onKernelRoute: String => Unit = _ => ()
)

object Emit:

  def emitProject(profiled: ProfiledService, opts: EmitOptions = EmitOptions()): List[EmittedFile] =
    val files = profiled.profile.language match
      case "python" => vowfox.codegen.python.EmitPython.emit(profiled, opts)
      case "go"     => vowfox.codegen.go.EmitGo.emit(profiled, opts)
      case "ts"     => vowfox.codegen.ts.EmitTs.emit(profiled, opts)
      case other =>
        throw new RuntimeException(
          s"unsupported profile language '$other' (known: python, go, ts)"
        )
    val checks = RelationStorage.links(profiled.ir).filter(_.required).map: link =>
      s"-- ${link.name}\n${link.missingSources};\n"
    if checks.isEmpty then files
    else files :+ EmittedFile(RelationStorage.checksPath, checks.mkString("\n"))
