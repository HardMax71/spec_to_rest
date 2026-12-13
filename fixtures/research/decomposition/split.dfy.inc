order := MakeDraft(st.next_order_id, customer_id);
  StoreDraft(st, order);
}

method MakeDraft(id: OrderId, customer: CustomerId) returns (draft: Order)
  requires OrderIdWhere(id) && CustomerIdWhere(customer)
  ensures draft.id == id && draft.customer_id == customer
  ensures draft.status == DRAFT && draft.items == {}
  ensures draft.subtotal == 0 && draft.tax == 0 && draft.total == 0
  ensures OrderInv(draft) && OrderInvGhost(draft)
{
  draft := Order(id, customer, DRAFT, {}, 0, 0, 0, 0, 0, None, None);
}

method StoreDraft(st: ServiceState, draft: Order)
  modifies st
  requires ServiceStateInv(st) && ServiceStateInvGhost(st)
  requires OrderInv(draft) && OrderInvGhost(draft)
  requires draft.id == st.next_order_id
  requires draft.status == DRAFT && draft.items == {}
  ensures st.next_order_id == old(st.next_order_id) + 1
  ensures st.orders == old(st.orders)[draft.id := draft]
  ensures ServiceStateInv(st) && ServiceStateInvGhost(st)
{
  st.next_order_id := st.next_order_id + 1;
  st.orders := st.orders[draft.id := draft];
}
