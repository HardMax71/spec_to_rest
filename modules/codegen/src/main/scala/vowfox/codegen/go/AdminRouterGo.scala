package vowfox.codegen.go

import vowfox.codegen.AdminModel
import vowfox.codegen.KernelTypes
import vowfox.convention.ScalarState
import vowfox.ir.Naming
import vowfox.ir.generated.VowfoxGenerated.ServiceIRFull
import vowfox.ir.generated.VowfoxGenerated.entFields
import vowfox.ir.generated.VowfoxGenerated.entName
import vowfox.ir.generated.VowfoxGenerated.entity_decl
import vowfox.ir.generated.VowfoxGenerated.fldName
import vowfox.ir.generated.VowfoxGenerated.irStateFields
import vowfox.ir.generated.VowfoxGenerated.stfName
import vowfox.ir.generated.VowfoxGenerated.svcEntities
import vowfox.profile.ProfiledService

// Spec-derived /admin router for go-chi, compiled into every build; main.go
// passes the bearer guard (auth.RequireAdmin) so the router stays free of
// module-path knowledge. Uses generic database/sql (bun.DB embeds *sql.DB) so
// no generated models are imported. Mirrors the reset / state / seed contract
// of AdminRouter (Python) and AdminRouterTs.
object AdminRouterGo:

  def emit(profiled: ProfiledService): String =
    val ir       = profiled.ir
    val entities = svcEntities(ir)
    val isPg     = profiled.profile.database == "postgres"

    def tbl(e: entity_decl): String =
      Naming.toTableName(entName(e))

    val scalarFields = ScalarState.fields(ir)
    val scalarReset =
      if scalarFields.isEmpty then ""
      else
        val sets = ScalarState
          .fieldsWithSeeds(ir)
          .map((sf, seed) => s"${ScalarState.columnName(stfName(sf))} = $seed")
          .mkString(", ")
        s"""\n\t\tif _, err := db.ExecContext(ctx, ${GoLit.str(
            s"UPDATE ${ScalarState.TableName} SET $sets WHERE id = 1"
          )}); err != nil {\n\t\t\thttp.Error(w, err.Error(), 500)\n\t\t\treturn\n\t\t}"""
    val resetStmts =
      if entities.isEmpty && scalarFields.isEmpty then "\t\t// no entities"
      else
        entities.reverse
          .map(e =>
            s"""\t\tif _, err := db.ExecContext(ctx, ${GoLit.str(
                s"DELETE FROM ${tbl(e)}"
              )}); err != nil {\n\t\t\thttp.Error(w, err.Error(), 500)\n\t\t\treturn\n\t\t}"""
          )
          .mkString("\n") + scalarReset

    val stateFields = irStateFields(ir)
    val stateAssigns = stateFields
      .map: f =>
        AdminModel.projectionFor(f, ir) match
          case Some(p) =>
            p.valueShape match
              case AdminModel.ProjectionValue.ScalarStateColumn(col) =>
                s"""\t\t{
                   |\t\t\trows, err := queryAll(ctx, db, ${GoLit.str(
                    s"SELECT $col FROM ${ScalarState.TableName} WHERE id = 1"
                  )})
                   |\t\t\tif err != nil {
                   |\t\t\t\thttp.Error(w, err.Error(), 500)
                   |\t\t\t\treturn
                   |\t\t\t}
                   |\t\t\tif len(rows) > 0 {
                   |\t\t\t\tstate[${GoLit.str(stfName(f))}] = rows[0][${GoLit.str(col)}]
                   |\t\t\t} else {
                   |\t\t\t\tstate[${GoLit.str(stfName(f))}] = nil
                   |\t\t\t}
                   |\t\t}""".stripMargin
              case shape =>
                val keyCol = Naming.toColumnName(p.keyFieldName)
                val entity = entities.find(e => entName(e) == p.entityName)
                def column(name: String): String =
                  val value = s"row[${GoLit.str(Naming.toColumnName(name))}]"
                  KernelTypes.fieldKind(ir, p.entityName, name) match
                    case Some(KernelTypes.Kind.Scalar("bool") | KernelTypes.Kind.OptOf(
                          KernelTypes.Kind.Scalar("bool")
                        )) => s"asBool($value)"
                    case _ => value
                val valExpr = shape match
                  case AdminModel.ProjectionValue.PrimitiveField(name) =>
                    column(name)
                  case _ =>
                    val fields = entity.toList.flatMap(entFields).map(fldName)
                    val names  = if fields.contains("id") then fields else "id" :: fields
                    names.map(n => s"${GoLit.str(Naming.toColumnName(n))}: ${column(n)}")
                      .mkString("map[string]any{", ", ", "}")
                val srcTbl = entity
                  .map(tbl)
                  .getOrElse(Naming.toTableName(p.entityName))
                shape match
                  case AdminModel.ProjectionValue.SeqRows =>
                    s"""\t\t{
                       |\t\t\trows, err := queryAll(ctx, db, ${GoLit.str(
                        s"SELECT * FROM $srcTbl ORDER BY $keyCol"
                      )})
                       |\t\t\tif err != nil {
                       |\t\t\t\thttp.Error(w, err.Error(), 500)
                       |\t\t\t\treturn
                       |\t\t\t}
                       |\t\t\txs := make([]any, 0, len(rows))
                       |\t\t\tfor _, row := range rows {
                       |\t\t\t\txs = append(xs, $valExpr)
                       |\t\t\t}
                       |\t\t\tstate[${GoLit.str(stfName(f))}] = xs
                       |\t\t}""".stripMargin
                  case _ =>
                    s"""\t\t{
                       |\t\t\trows, err := queryAll(ctx, db, ${GoLit.str(s"SELECT * FROM $srcTbl")})
                       |\t\t\tif err != nil {
                       |\t\t\t\thttp.Error(w, err.Error(), 500)
                       |\t\t\t\treturn
                       |\t\t\t}
                       |\t\t\tm := map[string]any{}
                       |\t\t\tfor _, row := range rows {
                       |\t\t\t\tm[fmt.Sprintf("%v", row[${GoLit.str(keyCol)}])] = $valExpr
                       |\t\t\t}
                       |\t\t\tstate[${GoLit.str(stfName(f))}] = m
                       |\t\t}""".stripMargin
          case None =>
            s"\t\tstate[${GoLit.str(stfName(f))}] = nil"
      .mkString("\n")

    val needsBool    = stateAssigns.contains("asBool(")
    val driverImport = if needsBool then "\t\"database/sql/driver\"\n" else ""
    val boolConversion =
      if needsBool then
        "func asBool(v any) any {\n\tb, err := driver.Bool.ConvertValue(v)\n\tif err != nil { return v }\n\treturn b\n}\n\n"
      else ""
    val seedTargets = AdminModel.seedTargets(ir)
    val seedHandlers = seedTargets
      .map(e => seedHandler(e, isPg, ir))
      .mkString("\n\n")
    val seedSection = if seedTargets.isEmpty then "" else "\n\n" + seedHandlers

    s"""|// Auto-generated by vowfox. Do not edit by hand.
        |//
        |// Bearer-guarded admin surface (state export / data import / re-initialize).
        |// The conformance suite (tests/) is its primary client; the contract
        |// (reset / state / seed) is identical across the fastapi/express targets.
        |
        |package admin
        |
        |import (
        |\t"context"
        |${driverImport}\t"encoding/json"
        |\t"fmt"
        |\t"net/http"
        |\t"strings"
        |\t"time"
        |
        |\t"github.com/go-chi/chi/v5"
        |\t"github.com/uptrace/bun"
        |)
        |
        |func join(xs []string) string { return strings.Join(xs, ", ") }
        |
        |func placeholders(n int, pg bool) string {
        |\tps := make([]string, n)
        |\tfor i := 0; i < n; i++ {
        |\t\tif pg {
        |\t\t\tps[i] = fmt.Sprintf("$$%d", i+1)
        |\t\t} else {
        |\t\t\tps[i] = "?"
        |\t\t}
        |\t}
        |\treturn strings.Join(ps, ", ")
        |}
        |
        |${boolConversion}func normalize(v any) any {
        |\tswitch x := v.(type) {
        |\tcase []byte:
        |\t\treturn normalizeText(string(x))
        |\tcase string:
        |\t\treturn normalizeText(x)
        |\tcase time.Time:
        |\t\treturn x.UTC().Format(time.RFC3339)
        |\tdefault:
        |\t\treturn v
        |\t}
        |}
        |
        |// A JSON-typed column comes back as its serialized text; the state
        |// projection must expose the real array or object, not the string.
        |func normalizeText(s string) any {
        |\ttrimmed := strings.TrimSpace(s)
        |\tif strings.HasPrefix(trimmed, "[") || strings.HasPrefix(trimmed, "{") {
        |\t\tvar decoded any
        |\t\tif err := json.Unmarshal([]byte(trimmed), &decoded); err == nil {
        |\t\t\treturn decoded
        |\t\t}
        |\t}
        |\treturn s
        |}
        |
        |func queryAll(ctx context.Context, db *bun.DB, q string) ([]map[string]any, error) {
        |\trows, err := db.QueryContext(ctx, q)
        |\tif err != nil {
        |\t\treturn nil, err
        |\t}
        |\tdefer func() { _ = rows.Close() }()
        |\tcols, err := rows.Columns()
        |\tif err != nil {
        |\t\treturn nil, err
        |\t}
        |\tout := make([]map[string]any, 0)
        |\tfor rows.Next() {
        |\t\tvals := make([]any, len(cols))
        |\t\tptrs := make([]any, len(cols))
        |\t\tfor i := range vals {
        |\t\t\tptrs[i] = &vals[i]
        |\t\t}
        |\t\tif err := rows.Scan(ptrs...); err != nil {
        |\t\t\treturn nil, err
        |\t\t}
        |\t\tm := map[string]any{}
        |\t\tfor i, c := range cols {
        |\t\t\tm[c] = normalize(vals[i])
        |\t\t}
        |\t\tout = append(out, m)
        |\t}
        |\treturn out, rows.Err()
        |}
        |
        |func Register(r chi.Router, db *bun.DB, guard func(http.Handler) http.Handler) {
        |\tr.With(guard).Post("/admin/reset", func(w http.ResponseWriter, req *http.Request) {
        |\t\tctx := req.Context()
        |\t\t_ = ctx
        |$resetStmts
        |\t\tw.WriteHeader(204)
        |\t})
        |
        |\tr.With(guard).Get("/admin/state", func(w http.ResponseWriter, req *http.Request) {
        |\t\tctx := req.Context()
        |\t\t_ = ctx
        |\t\tstate := map[string]any{}
        |$stateAssigns
        |\t\tw.Header().Set("Content-Type", "application/json")
        |\t\tw.WriteHeader(200)
        |\t\t_ = json.NewEncoder(w).Encode(state)
        |\t})$seedSection
        |}
        |""".stripMargin

  private def seedHandler(e: entity_decl, isPg: Boolean, ir: ServiceIRFull): String =
    val snake  = Naming.toSnakeCase(entName(e))
    val pk     = AdminModel.primaryKeyField(e, ir).getOrElse("id")
    val pkCol  = Naming.toColumnName(pk)
    val fields = entFields(e)
    val cols   = fields.map(f => (fldName(f), Naming.toColumnName(fldName(f))))
    val colChecks = cols
      .map: (_, col) =>
        s"""\t\tif v, ok := body[${GoLit.str(col)}]; ok {
           |\t\t\tcolNames = append(colNames, ${GoLit.str(col)})
           |\t\t\targs = append(args, v)
           |\t\t}""".stripMargin
      .mkString("\n")
    val insertExec =
      if isPg then
        s"""\t\tq := fmt.Sprintf("INSERT INTO ${Naming.toTableName(
            entName(e)
          )} (%s) VALUES (%s) RETURNING ${pkCol}", join(colNames), placeholders(len(args), true))
           |\t\tvar id any
           |\t\tif err := db.QueryRowContext(ctx, q, args...).Scan(&id); err != nil {
           |\t\t\thttp.Error(w, err.Error(), 500)
           |\t\t\treturn
           |\t\t}""".stripMargin
      else
        s"""\t\tq := fmt.Sprintf("INSERT INTO ${Naming.toTableName(
            entName(e)
          )} (%s) VALUES (%s)", join(colNames), placeholders(len(args), false))
           |\t\tres, err := db.ExecContext(ctx, q, args...)
           |\t\tif err != nil {
           |\t\t\thttp.Error(w, err.Error(), 500)
           |\t\t\treturn
           |\t\t}
           |\t\tid, _ := res.LastInsertId()""".stripMargin
    s"""|\tr.With(guard).Post(${GoLit.str(
         s"/admin/seed/$snake"
       )}, func(w http.ResponseWriter, req *http.Request) {
        |\t\tctx := req.Context()
        |\t\tvar body map[string]any
        |\t\tif err := json.NewDecoder(req.Body).Decode(&body); err != nil {
        |\t\t\thttp.Error(w, err.Error(), 400)
        |\t\t\treturn
        |\t\t}
        |\t\t_ = body
        |\t\tcolNames := make([]string, 0)
        |\t\targs := make([]any, 0)
        |$colChecks
        |$insertExec
        |\t\tw.Header().Set("Content-Type", "application/json")
        |\t\tw.WriteHeader(201)
        |\t\t_ = json.NewEncoder(w).Encode(map[string]any{${GoLit.str(pkCol)}: id})
        |\t})""".stripMargin
