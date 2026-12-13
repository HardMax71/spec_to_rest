order := Order(st.next_order_id, customer_id, DRAFT, {}, 0, 0, 0, 0, 0, None, None);
  st.next_order_id := st.next_order_id + 1;
  st.orders := st.orders[order.id := order];
}
