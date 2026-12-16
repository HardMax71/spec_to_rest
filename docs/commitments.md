# Track a promise until it is fulfilled

A shop still owes a customer money after it sends a payment request. A **commitment** records what the shop owes and what evidence can close the case. [See the difference between a request and a receipt](handoffs.md#when-is-the-work-done).

Use `expect` to check the answer to one event. Use `commitment` to protect the promise across every step, even when a different team takes over.

## Commitments

In the [credit process](../examples/credits/v2.vow), support takes over a late transfer. A receipt arrives for the correct amount but the wrong account. Run the example and watch the `pending Reimburse` line. It survives the escalation and the wrong receipt. Only the matching receipt clears it.

```sh
./vow run examples/credits/v2.vow
```

```text
commitment Reimburse {
  issue on Desk.Approve
  keep account, amount
  pending Due | Escalated
  settle on Bank.Paid
}
```

Place the declaration after the process and before named examples. The state carries the terms of each promise. Your application must save that state to recover open commitments after a restart.

- `issue on Desk.Approve` requires the opening event on a fresh case to establish the duty. To issue it later, write a clause such as `issue in Review on Manager.Approve`. Every well-typed input on that route must succeed. The same issue event in any other state must be rejected.
- `keep` names one or more immutable terms. Each name must identify exactly one field of the issuing state or event. Every pending state and the receipt must have fields with those same names and types. They can have other fields in any order.
- `pending` lists the states where the duty is outstanding. The issuing state must be outside this list. Ordinary events can move an open case between pending states, provided the terms stay equal. They cannot silently create or clear a duty.
- `settle on Bank.Paid` requires the handler to leave the pending states when all fields in `keep` match. To record a specific outcome, write `settle on Bank.Paid into Paid`. The `Paid` state must then retain the terms. A mismatched receipt or a receipt with no open duty must be rejected. A request to a sink cannot serve as a receipt.

Choose an event that actually creates the obligation. If the business can decline a request, distinguish the request from the approval. Each declaration tracks one outstanding duty per case. Several duties can be open at once. Each requires a separate receipt event. Receipt events cannot also issue duties.

`vow inspect` shows the inferred types. A missing, ambiguous or mistyped term gives `V128`. A violating transition gives `V210` with the state, event and required behavior. `vow run` reports pending duties after every step, including rejections.

Try changing both the `Clock.Overdue` handler and its expectation to `-> Paid`. Both now agree on the wrong answer. The commitment still catches the missing payment evidence.

## Time and evidence

In the credit example the host decides when a payment is overdue. The compiler can check what happens on `Clock.Overdue`, but has no dates to compare. When timing is part of the policy, supply the due time at issue and declare how to judge the evidence.

The [delivery process](../examples/deliveries/v2.vow) receives both the time the courier signed and the time the desk observed the signature. The contract uses the signature time.

```text
commitment Deliver {
  issue on Desk.Accept
  keep parcel
  pending Waiting | Escalated
  settle on Courier.Signed
  deadline due inclusive {
    check on Clock.Tick at now overdue Escalated
    receipt at occurred timely Delivered late DeliveredLate
  }
}
```

`due` comes from the issuing state or event. The compiler includes it in the outstanding terms automatically. Leave it out of `keep` so the courier only needs to identify the parcel. Each pending state must retain the original parcel and due time. The deadline, clock reading and receipt timestamp must share one instant type.

| Boundary | First check requiring escalation | Timely receipt |
| --- | --- | --- |
| `inclusive` | `now > due` | `occurred <= due` |
| `exclusive` | `now >= due` | `occurred < due` |

Write handlers for both the clock and the receipt. The declaration checks them independently.

- Use a separate check event for each deadline. The first qualifying check must enter the overdue state. Reject checks before expiry, after escalation or without an open duty. Use an `expect` rule for any required request to support.
- Accept matching receipts in every pending state, including the overdue state. A delivery can be timely even if the receipt arrives after escalation. A late delivery remains late even if no check has arrived.
- Choose two distinct settled states outside the issuing and pending states. Both must save the protected fields, due time and trusted timestamp under their original names. Later steps may update other fields but must preserve that outcome and its evidence. Only a matching receipt may create either outcome.

Try `./vow run examples/deliveries/v2.vow`. In the first example, the courier signed exactly at the cutoff. The report arrived after escalation, but the result is still `Delivered`.

`V130` reports an invalid deadline declaration. `V210` shows a violating input. The host computes due dates, schedules and delivers checks, and decides which timestamps to trust. The compiler uses the supplied times as written. They may go backward, and a signature may even postdate its observation.

Your application must check who sent the receipt, match it to the right case and recognize repeated deliveries. If a case can issue another duty after settlement, include a fresh identifier in the protected terms so that an old receipt cannot settle a new duty. The host also owns any business calendar and allocation of one receipt across multiple cases.

## Partial fulfillment and cancellation

A depot accepts an order for 12 units. Four ship before the customer asks to cancel. Three more ship while the shop waits for confirmation. Five remain. The [order process](../examples/orders/v2.vow) makes the depot authoritative for the quantity left to ship and a separate ledger authoritative for restoring credit.

```text
commitment Ship {
  issue on Shop.Accept
  keep order
  pending Open | Stopping
  partial on Depot.Progress remaining units from total
  settle on Depot.Completed into Delivered
  cancel in Stopping on Depot.Stopped into Crediting
    compensate Restore on Ledger.Credited into Restored
}
```

Run `./vow run examples/orders/v2.vow` to see why the depot's old confirmation for eight fails.

The opening event supplies `order` and `total`. Both pending states store the order identity, original total and current balance. The handler sets `units = total` when the case opens. Both quantities use the same named integer range with a positive lower bound and at least two possible values.

| Evidence | Required result |
| --- | --- |
| `Depot.Progress` reports 8 left, then 5 left | Save each smaller balance in the same pending state. Keep the original total. |
| A report repeats 5 or goes back to 8 | Reject it. Treat each report as an absolute balance. |
| `Depot.Completed` confirms all 5 remaining units shipped | Enter `Delivered`. Keep 5 as the size of the final shipment. Nothing remains due. |
| `Depot.Stopped` confirms 5 while stopping | Enter `Crediting`. End the shipping duty and open `Restore` for exactly 5 in the same decision. |
| `Ledger.Credited` confirms 5 for this order | Enter `Restored`. Clear the credit duty and retain the evidence. |

Every report and receipt must match the fields named in `keep`. With `partial`, each also carries the balance field. Among ordinary events, only a progress report can lower a pending balance. The other receipts must match it exactly. A final receipt closes the duty, so there is no progress report for zero. If a partner sends increments, the host must deduplicate them and maintain an authoritative balance before supplying these events.

A cancellation request is an ordinary transition to `Stopping`. The depot can still complete the order there. `cancel in Stopping` accepts confirmation only in that state. Omit `in Stopping` to allow confirmation in every pending state. Omit `compensate` to record a release with no further duty. You can use cancellation independently of partial fulfillment.

Use a separate source event for each evidence role. Name the fulfillment state with `into` or use the two deadline outcomes. A partial report preserves the due time and any escalation.

Cancellation and compensation states retain the terms in effect at confirmation, including the balance, total and due time. Give each outcome a distinct state outside the issue and pending states. Later transitions must preserve that state and its protected fields, except when the matching compensation receipt closes the credit duty.

`compensate` supports one follow-up duty for the same terms and units. The compiler checks the transfer and the receipt. An `expect` rule in the example separately requires `emit Accounts.Restore(order, units)` on confirmation. The host must persist the state and requests together and deliver them safely. A request by itself never proves the ledger applied a credit.

`V131` reports invalid lifecycle declarations. `V210` shows an input that violates one. Try replacing `left < units` with `left <= units` in a progress handler. The checker shows why accepting a repeated report breaks the rule.

## When a report was wrong

An increase in the balance cannot tell you which earlier report changed. Use a [receipt journal](journal.md) to correct an individual report by ID. Before deploying a new policy, [check the migration](migrations.md#preserving-a-commitment) to protect duties already in progress.
