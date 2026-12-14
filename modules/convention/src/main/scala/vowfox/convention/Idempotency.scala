package vowfox.convention

import vowfox.ir.generated.VowfoxGenerated.*

object Idempotency:
  val property  = "idempotency_key"
  val tableName = "vowfox_idempotency"

  def operations(ir: ServiceIRFull): Set[String] =
    svcConventions(ir).toList.flatMap(cvdRules).collect {
      case ConventionRuleFull(op, `property`, None, CvOk(PvBool(true)), _) => op
    }.toSet

  def table: table_spec =
    TableSpec(
      tableName,
      "",
      List(
        ColumnSpec("scope_hash", "TEXT", false, None),
        ColumnSpec("payload_hash", "TEXT", false, None),
        ColumnSpec("expires_at", "BIGINT", false, None),
        ColumnSpec("reply", "TEXT", false, None)
      ),
      "scope_hash",
      Nil,
      Nil,
      List(IndexSpec("idx_vowfox_idempotency_expires_at", List("expires_at"), false, None))
    )
