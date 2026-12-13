package vowfox.cli

import vowfox.codegen.Emit
import vowfox.codegen.EmittedFile
import vowfox.convention.RelationStorage

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

enum FileAction derives CanEqual:
  case Create, Update, Unchanged, Preserved, Delete

final case class FilePlan(action: FileAction, path: String)

object Plan:
  def staleChecks(files: List[EmittedFile], outRoot: Path): Option[FilePlan] =
    val name     = RelationStorage.checksPath
    val existing = outRoot.resolve(name)
    Option.when(
      !files.exists(_.path == name) &&
        !Files.isSymbolicLink(existing.getParent) &&
        Files.isRegularFile(existing, LinkOption.NOFOLLOW_LINKS) &&
        Emit.originalChecks(new String(Files.readAllBytes(existing), StandardCharsets.UTF_8))
    )(FilePlan(FileAction.Delete, name))

  def classify(files: List[EmittedFile], outRoot: Path): List[FilePlan] =
    val outputs = files.map: f =>
      val abs = outRoot.resolve(f.path)
      if Files.exists(abs) then
        if f.preserve then FilePlan(FileAction.Preserved, f.path)
        else
          val onDisk = Files.readAllBytes(abs)
          val want   = f.content.getBytes(StandardCharsets.UTF_8)
          if java.util.Arrays.equals(onDisk, want) then FilePlan(FileAction.Unchanged, f.path)
          else FilePlan(FileAction.Update, f.path)
      else FilePlan(FileAction.Create, f.path)
    outputs ++ staleChecks(files, outRoot)

  def render(plans: List[FilePlan], palette: Palette): String =
    val rows = plans.sortBy(_.path).map: p =>
      val label = p.action match
        case FileAction.Delete    => palette.yellow("delete   ")
        case FileAction.Create    => palette.green("create   ")
        case FileAction.Update    => palette.yellow("update   ")
        case FileAction.Unchanged => palette.dim("unchanged")
        case FileAction.Preserved => palette.dim("preserve ")
      s"  $label ${p.path}"
    rows.mkString("\n")

  final case class Tally(create: Int, update: Int, unchanged: Int, preserved: Int, deleted: Int):
    def total: Int =
      create + update + unchanged + preserved + deleted

  def tally(plans: List[FilePlan]): Tally =
    Tally(
      create = plans.count(_.action == FileAction.Create),
      update = plans.count(_.action == FileAction.Update),
      unchanged = plans.count(_.action == FileAction.Unchanged),
      preserved = plans.count(_.action == FileAction.Preserved),
      deleted = plans.count(_.action == FileAction.Delete)
    )
