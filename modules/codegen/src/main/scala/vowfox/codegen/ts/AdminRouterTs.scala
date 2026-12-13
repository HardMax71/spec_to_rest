package vowfox.codegen.ts

import vowfox.codegen.AdminModel
import vowfox.convention.ScalarState
import vowfox.ir.Naming
import vowfox.ir.generated.VowfoxGenerated.entFields
import vowfox.ir.generated.VowfoxGenerated.entName
import vowfox.ir.generated.VowfoxGenerated.entity_decl
import vowfox.ir.generated.VowfoxGenerated.fldName
import vowfox.ir.generated.VowfoxGenerated.fldType
import vowfox.ir.generated.VowfoxGenerated.irStateFields
import vowfox.ir.generated.VowfoxGenerated.isDateTimeType
import vowfox.ir.generated.VowfoxGenerated.stfName
import vowfox.ir.generated.VowfoxGenerated.svcEntities
import vowfox.ir.generated.VowfoxGenerated.svcTypeAliases
import vowfox.profile.ProfiledService

object AdminRouterTs:

  final private case class Col(tsField: String, columnName: String, isDate: Boolean)

  def emit(profiled: ProfiledService): String =
    val ir       = profiled.ir
    val entities = svcEntities(ir)

    def colsOf(e: entity_decl): List[Col] =
      entFields(e).map: f =>
        Col(
          tsField = fldName(f),
          columnName = Naming.toColumnName(fldName(f)),
          isDate = isDateTimeType(svcTypeAliases(ir), fldType(f))
        )

    def accessor(e: entity_decl): String =
      Naming.toCamelCase(entName(e))

    val rowToDictFns = entities
      .map: e =>
        val cols     = colsOf(e)
        val identity = Option.unless(cols.exists(_.columnName == "id"))("    id: Number(r.id),")
        val pairs = cols
          .map: c =>
            val v =
              if c.isDate then
                s"r.${c.tsField} == null ? null : new Date(r.${c.tsField} as string | Date).toISOString()"
              else s"r.${c.tsField}"
            s"""    ${tsKey(c.columnName)}: $v,"""
          .prependedAll(identity)
          .mkString("\n")
        s"""function rowToDict_${entName(e)}(r: Record<string, unknown>): Record<string, unknown> {
           |  return {
           |$pairs
           |  };
           |}""".stripMargin
      .mkString("\n\n")

    val resetStmts =
      if entities.isEmpty && ScalarState.fields(ir).isEmpty then "      // no entities"
      else
        val scalarReset =
          if ScalarState.fields(ir).isEmpty then ""
          else
            val seeds = ScalarState
              .fieldsWithSeeds(ir)
              .map: (sf, seed) =>
                s"${Naming.toCamelCase(ScalarState.columnName(stfName(sf)))}: $seed"
              .mkString(", ")
            s"\n      await (prisma as unknown as AnyPrisma).serviceState.updateMany({ data: { $seeds } });"
        entities.reverse
          .map(e => s"      await (prisma as unknown as AnyPrisma).${accessor(e)}.deleteMany();")
          .mkString("\n") + scalarReset

    val stateFields    = irStateFields(ir)
    val neededEntities = AdminModel.entityBackedProjectionNames(ir)
    val stateRowDecl =
      if ScalarState.fields(ir).isEmpty then ""
      else
        "      const stateRow = await (prisma as unknown as AnyPrisma).serviceState.findFirst();\n"
    val seqEntities = stateFields
      .flatMap(f => AdminModel.projectionFor(f, ir))
      .collect:
        case p if p.valueShape == AdminModel.ProjectionValue.SeqRows => p.entityName
      .toSet
    val rowsDecls = stateRowDecl + neededEntities
      .flatMap(en => entities.find(e => entName(e) == en))
      .map: e =>
        val order =
          if seqEntities.contains(entName(e)) then "{ orderBy: { id: 'asc' } }" else ""
        s"      const rows_${entName(e)} = await (prisma as unknown as AnyPrisma).${accessor(e)}.findMany($order);"
      .mkString("\n")
    val stateProps = stateFields
      .map: f =>
        AdminModel.projectionFor(f, ir) match
          case Some(p) =>
            p.valueShape match
              case AdminModel.ProjectionValue.ScalarStateColumn(col) =>
                val tsField = Naming.toCamelCase(col)
                s"        ${tsKey(stfName(f))}: stateRow == null ? null : Number((stateRow as Record<string, unknown>).$tsField)," // prisma BigInt does not JSON-serialize
              case AdminModel.ProjectionValue.SeqRows =>
                s"""        ${tsKey(stfName(f))}: rows_${p.entityName}.map(
                   |          (r: Record<string, unknown>) => rowToDict_${p.entityName}(r),
                   |        ),""".stripMargin
              case shape =>
                val keyTs = p.keyFieldName
                val value = shape match
                  case AdminModel.ProjectionValue.PrimitiveField(name) =>
                    s"r.$name"
                  case _ =>
                    s"rowToDict_${p.entityName}(r)"
                s"""        ${tsKey(stfName(f))}: Object.fromEntries(
                   |          rows_${p.entityName}.map((r: Record<string, unknown>) => [
                   |            String(r.$keyTs), $value,
                   |          ]),
                   |        ),""".stripMargin
          case None =>
            s"        ${tsKey(stfName(f))}: null,"
      .mkString("\n")

    val seedTargets = AdminModel.seedTargets(ir)
    val seedHandlers = seedTargets
      .map: e =>
        val snake = Naming.toSnakeCase(entName(e))
        val pk    = AdminModel.primaryKeyField(e).getOrElse("id")
        val pkTs  = pk
        val cols  = colsOf(e)
        val dataPairs = cols
          .map: c =>
            val src =
              if c.isDate then
                s"""body[${jsStr(c.columnName)}] == null ? undefined : new Date(body[${jsStr(
                    c.columnName
                  )}] as string)"""
              else s"""body[${jsStr(c.columnName)}]"""
            s"""          ${c.tsField}: $src,"""
          .mkString("\n")
        s"""  app.post('/admin/seed/$snake', requireAdmin, (req: Request, res: Response): void => {
           |    void (async () => {
           |      const body = req.body as Record<string, unknown>;
           |      const created = await (prisma as unknown as AnyPrisma).${accessor(e)}.create({
           |        data: {
           |$dataPairs
           |        },
           |      });
           |      res.status(201).json({ ${tsKey(pk)}: created.$pkTs });
           |    })().catch((e: unknown) => {
           |      res.status(500).json({ detail: String(e) });
           |    });
           |  });""".stripMargin
      .mkString("\n\n")
    val seedSection =
      if seedTargets.isEmpty then "" else "\n" + seedHandlers + "\n"

    s"""import type { Express, Request, Response } from 'express';

import { requireAdmin } from '../middleware/auth.js';
import { prisma } from '../prisma.js';

// Bearer-guarded admin surface (state export / data import / re-initialize). The
// conformance suite is its primary client; the contract (reset / state / seed) is
// identical across the fastapi / chi / express targets.

type AnyPrisma = Record<string, {
  deleteMany: () => Promise<unknown>;
  findMany: (args?: unknown) => Promise<Array<Record<string, unknown>>>;
  findFirst: () => Promise<Record<string, unknown> | null>;
  create: (args: { data: Record<string, unknown> }) => Promise<Record<string, unknown>>;
  updateMany: (args: { data: Record<string, unknown> }) => Promise<unknown>;
}>;

$rowToDictFns

export const registerAdminRoutes = (app: Express): void => {
  app.post('/admin/reset', requireAdmin, (_req: Request, res: Response): void => {
    void (async () => {
$resetStmts
      res.status(204).end();
    })().catch((e: unknown) => {
      res.status(500).json({ detail: String(e) });
    });
  });

  app.get('/admin/state', requireAdmin, (_req: Request, res: Response): void => {
    void (async () => {
$rowsDecls
      res.status(200).json({
$stateProps
      });
    })().catch((e: unknown) => {
      res.status(500).json({ detail: String(e) });
    });
  });
$seedSection};
""".stripMargin

  private def tsKey(s: String): String =
    if s.matches("[A-Za-z_][A-Za-z0-9_]*") then s else jsStr(s)

  private def jsStr(s: String): String =
    "'" + s.replace("\\", "\\\\").replace("'", "\\'") + "'"
