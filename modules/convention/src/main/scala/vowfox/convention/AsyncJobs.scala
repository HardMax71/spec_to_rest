package vowfox.convention

import vowfox.ir.generated.VowfoxGenerated.*

object AsyncJobs:
  val property  = "async"
  val tableName = "vowfox_jobs"

  def operations(ir: ServiceIRFull): Set[String] =
    OperationFlags.enabled(ir, property)

  def path(handler: String): String =
    s"/jobs/$handler/{job_id}"

  def table: table_spec =
    val fields = List(
      "job_id",
      "operation",
      "owner_hash",
      "scope_hash",
      "payload_hash",
      "payload",
      "outcome",
      "reply"
    )
    TableSpec(
      tableName,
      "",
      fields.map(name => ColumnSpec(name, "TEXT", false, None)) :+
        ColumnSpec("submitted", "BIGINT", false, None) :+
        ColumnSpec("lease", "BIGINT", false, None),
      "job_id",
      Nil,
      Nil,
      List(
        IndexSpec("idx_vowfox_jobs_scope", List("scope_hash"), true, None),
        IndexSpec("idx_vowfox_jobs_pending", List("operation", "outcome", "submitted"), false, None)
      )
    )
