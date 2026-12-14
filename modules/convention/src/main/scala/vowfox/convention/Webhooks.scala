package vowfox.convention

import vowfox.ir.generated.VowfoxGenerated.*

object Webhooks:
  val property      = "webhook"
  val subscriptions = "vowfox_subscriptions"
  val outbox        = "vowfox_deliveries"

  def operations(ir: ServiceIRFull): Set[String] =
    OperationFlags.enabled(ir, property)

  def path(handler: String): String =
    s"/subscriptions/$handler"

  def tables: List[table_spec] =
    val subscriber = ColumnSpec("subscription_id", "TEXT", false, None)
    val ids        = List("event_id", "payload", "outcome", "lease")
    val counts     = List("attempts", "available")
    val columns = subscriber :: (ids.map(name => ColumnSpec(name, "TEXT", false, None)) ++
      counts.map(name => ColumnSpec(name, "BIGINT", false, None)))
    List(
      TableSpec(
        subscriptions,
        "",
        List(subscriber, ColumnSpec("destination", "TEXT", false, None)),
        "subscription_id",
        Nil,
        Nil,
        Nil
      ),
      TableSpec(
        outbox,
        "",
        columns,
        "event_id",
        List(ForeignKeySpec("subscription_id", subscriptions, "subscription_id", "CASCADE")),
        Nil,
        List(
          IndexSpec("idx_vowfox_deliveries_ready", List("outcome", "available"), false, None),
          IndexSpec("idx_vowfox_deliveries_subscription", List("subscription_id"), false, None)
        )
      )
    )
