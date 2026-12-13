service Orders {
  enum Status { PLACED, PAID }
  entity Order {
    id: Int
    status: Status
    total: Int
  }

  transition Lifecycle {
    entity: Order
    field: status
    PLACED -> PAID via RecordPayment when paymentCaptured(order_id) and amount = total
  }

  operation RecordPayment {
    input: order_id: Int, amount: Int
    requires: amount > 0
    ensures: true
  }
}
