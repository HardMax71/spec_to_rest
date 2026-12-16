# Follow work across teams

A customer places an order. The warehouse reserves stock and the bank confirms payment. Can the shop ask the courier to dispatch?

In the [checkout example](flows.md#check-both-orders-of-arrival), either reply can arrive first. Both must belong to this order.

| What the shop has received | Next action |
| --- | --- |
| The order only | Ask for payment and a stock reservation. |
| Just the payment confirmation | Wait for stock. |
| Just the stock confirmation | Wait for payment. |
| Both confirmations | Request dispatch once. |

One order is a **case**. The rules connecting the shop, the warehouse and the bank form a **flow**. The check counts three accepted steps for one order. Submitting the order counts as one step, and each confirmation counts as another.

A count of steps says nothing about how long a reply will take. The shop could still wait days for the bank.

## When is the work done?

A dispatch request tells the courier what to do. To promise delivery to the customer, the shop also needs evidence that the parcel arrived. The checkout example ends at the request.

A separate [delivery example](commitments.md#time-and-evidence) keeps that promise open. A **commitment** records what someone still owes and which evidence settles it.

Imagine the parcel is due by 5 pm, including 5 pm exactly.

1. At 5 pm the courier records a signature for the parcel.
2. The deadline passes before the shop has seen the signature. Support starts tracing the parcel.
3. The receipt arrives. It identifies the right parcel and says the customer signed at 5 pm. The shop records an on-time delivery.

The shop uses the time of signing. If your policy uses the time the receipt arrives, the same story has a different answer. Decide which clock matters before asking anyone to write the rule.

## What if a receipt is wrong?

In the [credit example](commitments.md#commitments), the desk owes $12 to account A. A receipt shows $12 went to account B. The amount matches, but the desk still owes account A. Only a matching receipt settles this case.

Ask who can confirm a payment, how your team checks its source and who can [correct a report](journal.md). A rule can compare account numbers. Your application must establish that a message really came from the bank.
