package vowfox.convention

import vowfox.ir.Naming
import vowfox.ir.generated.VowfoxGenerated.*
import vowfox.ir.idx

object RelationStorage:
  val checksPath = "checks/relations.sql"

  final case class Link(
      name: String,
      source: String,
      target: String,
      sourceTable: String,
      targetTable: String,
      required: Boolean,
      many: Boolean
  ):
    val sqlName: String = "rel_" + Naming.toColumnName(name)

    def table(sourceId: String, targetId: String): table_spec =
      val key = if many then List("source_id", "target_id") else List("source_id")
      TableSpec(
        sqlName,
        name,
        List(
          ColumnSpec("id", "BIGSERIAL", false, None),
          ColumnSpec("source_id", sourceId, false, None),
          ColumnSpec("target_id", targetId, false, None)
        ),
        "id",
        List(
          ForeignKeySpec("source_id", sourceTable, "id", "CASCADE"),
          ForeignKeySpec("target_id", targetTable, "id", if required then "RESTRICT" else "CASCADE")
        ),
        Nil,
        List(
          IndexSpec(s"idx_${sqlName}_membership", key, true, None),
          IndexSpec(s"idx_${sqlName}_target", List("target_id"), false, None)
        )
      )

    def missingSources: String =
      s"SELECT s.id FROM $sourceTable s WHERE NOT EXISTS (SELECT 1 FROM $sqlName r WHERE r.source_id = s.id)"

  def links(ir: ServiceIRFull): List[Link] =
    def table(name: String): String =
      Path.getConvention(svcConventions(ir), name, "db_table").getOrElse(Naming.toTableName(name))
    irStateFields(ir).flatMap: sf =>
      stfType(sf) match
        case RelationTypeF(from, m, to, _) =>
          for
            src <- ir.idx.entityNameOf(from)
            dst <- ir.idx.entityNameOf(to)
          yield Link(
            stfName(sf),
            src,
            dst,
            table(src),
            table(dst),
            relationRequired(m),
            relationMany(m)
          )
        case _ => None

  def warnings(ir: ServiceIRFull): List[String] =
    val relations = links(ir)
    val backed    = relations.map(_.name).toSet
    val manual = relations.map: link =>
      val base =
        s"${link.name} needs transactional writes to ${link.sqlName}. Generated entity handlers do not maintain its links."
      if link.required then
        base + s" Before commit, ensure the query for ${link.name} in $checksPath returns no rows."
      else base
    val scalar = irStateFields(ir).collect:
      case StateFieldDeclFull(name, _: RelationTypeF, _) if !backed(name) =>
        s"$name has no entity link table. Check key membership and multiplicity in the operation."
    val collections = svcEntities(ir).flatMap: e =>
      entFields(e).collect:
        case f if collectionElementType(svcTypeAliases(ir), fldType(f)).isDefined =>
          s"${entName(e)}.${fldName(f)} needs application validation for collection membership."
    manual ++ scalar ++ collections
