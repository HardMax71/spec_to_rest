# Coordinate payment and stock

A sale needs two confirmations. The depot can reserve stock while the customer is paying. Either answer can arrive first. Only the second confirmation should release the order to the courier.

## Check both orders of arrival

The [checkout flow](examples/checkout/shop.flow) connects three ordinary decisions. Each `use` reads a sibling file of the same name, such as [Payment.vow](examples/checkout/Payment.vow). Each participant has its own saved state in this case. All three use the same [order identity](examples/checkout/Shop/Types.v1.vowlib).

```sh
./vow explore examples/checkout/shop.flow
```

```text
TERMINATES | Checkout | 5 configurations | 3 offers | closed inputs | at most 3 accepted external events
```

The five configurations are a fresh case, a case waiting for both confirmations, either of the two confirmations alone and the completed case. Delete the last `offer` in a copy beside the original. Run `explore` on that copy to see a sequence that reaches a deadlock.

- `link Sale.Billing.Collect -> Payment.Billing.Collect` passes a request to another participant as an event. Field names and types must match. Across participants, import each field type from the same pinned library. A linked event can only come from inside the flow.
- `finish` names one or more final states separated by `|`. A finished participant rejects further input. A final state cannot carry an outstanding commitment.
- `avoid Sale.Sent and Payment.Waiting` forbids that combination at the end of an external step. An attempted violation aborts the step.
- `offer` supplies a concrete external event. The checker tries every offer at every unfinished configuration, including repeats. For a closed flow these are the only external inputs.
- To allow other payloads, declare an inlet such as `accept Sale.Desk.Submit` before the offers. Check every event type you need. Exploration still uses the concrete offers and marks the result `SAMPLES ONLY`. The runtime checks the declared input types and all applicable rules for every new payload.

Use one case per order. A non-journaled process can participate in a flow. For a process using a [receipt journal](JOURNAL.md), use its generated journal API. The flow loader rejects attempts to bypass it.

## Share one resource

A studio prints a cover and an insert on the same press. The operator chooses which to print first. The second job must wait for a receipt from the first. The [batch](examples/studio/batch.flow) uses two instances of [the same job](examples/studio/Job.vow).

```text
use Slot finish Complete
use Job as Cover finish Done
use Job as Insert finish Done
```

`Cover` and `Insert` have independent states. Links address each instance by its local name. [Slot](examples/studio/Slot.vow) decides which job may print. The rule `avoid Cover.Printing and Insert.Printing` checks that they never both hold the press after an accepted input.

```sh
batch=examples/studio/batch.flow
log=$(mktemp -d)/press.log
./vow explore "$batch"
./vow post "$batch" "$log" --at 0 --id open 'Slot.Desk.Open'
./vow post "$batch" "$log" --at 1 --id choose 'Slot.Desk.Choose(first=Insert)'
./vow post "$batch" "$log" --at 2 --id insert 'Insert.Press.Printed'
./vow post "$batch" "$log" --at 3 --id cover 'Cover.Press.Printed'
```

The example simulates receipts. In a live system the worker must associate each receipt with the correct job and request. The checker explores both orders and finds a bound of four accepted inputs. The lock covers one batch. If other batches use the same physical press, route them through one owner or let an external scheduler allocate capacity. Separate logs cannot enforce mutual exclusion across batches.

## Restart a case

In a source checkout, use `./target/vow`. In a bundle, use `./vow`. Choose a new case file in a private local directory. Each line below starts a new process.

```sh
flow=examples/checkout/shop.flow
order=$(mktemp -d)/order.log
./vow post "$flow" "$order" --id submit --at 0 'Sale.Desk.Submit(order=@Blue)'
./vow pending "$flow" "$order"
```

The sale opens the payment and stock decisions together. Their requests for outside work are still pending.

```text
REQUEST submit.1 at 0 Payment.Work.Charge(order=@Blue)
REQUEST submit.2 at 0 Stock.Work.Hold(order=@Blue)
```

A person, a script or a separate service can deliver those requests. After delivery, acknowledge each request. When the depot and bank confirm completion, submit their events.

```sh
./vow ack "$flow" "$order" submit.1
./vow ack "$flow" "$order" submit.2
./vow post "$flow" "$order" --id stock --at 1 'Stock.Depot.Held(order=@Blue)'
./vow post "$flow" "$order" --id paid --at 2 'Payment.Bank.Paid(order=@Blue)'
./vow pending "$flow" "$order"
```

The case now says `FINISHED` and still has one request, `paid.1` for the courier. An acknowledgement records delivery. A business receipt changes the decision. Keep those responsibilities separate.

## Connect a worker

Call the executable with argument arrays. Treat case files as private data. Never interpolate untrusted values into a shell command. Use a single case path and a stable external case identifier across workers.

1. Read `pending --ready` with the flow and case paths. Each `REQUEST` line gives the case-local request ID, earliest delivery time in Unix milliseconds and the typed payload. A `TIMER` line describes a scheduled event.
2. Use the case identifier and request ID together as the external idempotency key. A crash between delivery and `ack` can cause another delivery attempt. Coordinate workers or use an idempotent recipient. Reading pending work does not reserve it.
3. After a temporary failure, call `defer` with the request ID and `--due` time. Run `ack` only after delivery. Repeated acknowledgements are safe.
4. Authenticate the sender in your adapter. Submit a typed response using `post` with a stable alphanumeric ID and the expected revision. Only accepted inputs advance the revision. Repeating an accepted input with its original revision returns `DUPLICATE`. A changed input under that ID fails. After `StaleRevision`, reload and decide if the event still applies.

Use `schedule` to persist a future event and `tick` to attempt the earliest due timer. Suppose a depot receipt is already in hand and a worker needs to queue it for processing. Try this in a separate case. The timestamp `0` makes the event immediately eligible.

```sh
demo=$(mktemp -d)/demo.log
./vow post "$flow" "$demo" --id submit --at 0 'Sale.Desk.Submit(order=@Blue)'
./vow schedule "$flow" "$demo" --id stock --due 0 'Stock.Depot.Held(order=@Blue)'
./vow tick "$flow" "$demo"
```

Only schedule a receipt if you already have trusted evidence. A timer alone cannot establish that the depot held stock. For business deadlines, schedule a clock event in a process with a [deadline](LANGUAGE.md#time-and-evidence). A worker must invoke `tick`. A due event can be rejected by the current state. The runtime records that attempt once without advancing the case revision.

## Change the participants in a live case

The [revised checkout](examples/checkout/record.flow) moves the payment record into a separate [audit process](examples/checkout/Audit.vow). A successful replay of a completed order could still miss a change that only affects orders awaiting payment. First compare all possible histories for these closed offers.

```sh
new=examples/checkout/record.flow
./vow explore "$new"
./vow diff "$flow" "$new"
```

```text
PRESERVED | Checkout | 5 reachable pairs | 3 offers | closed inputs
```

The comparison checks the same external input on both versions after every reachable pair of states. It compares refusals, ordered requests, completion and protected records. An extra or missing offer, a changed public contract or a changed participant with commitments stops the comparison. A behavioral difference includes a shortest input history that exposes it. Internal state names can differ.

With the completed `$order` case from [Restart a case](#restart-a-case), pause its workers and run the following commands.

```sh
./vow upgrade "$flow" "$new" "$order" --out "$order.next"
./vow pending "$new" "$order.next"
```

The new case contains the additional audit record. It retains the original event IDs, revision, delivery acknowledgements and scheduled work. Switch workers to the new flow and case file together. Keep the same external case identifier, and archive the old file. Running both copies could duplicate delivery.

`upgrade` replays the accepted history on both flows. It compares each result, issued work, completion status and the saved states of participants with commitments. The flow name, external contract and sources of protected participants must stay stable. An incompatible record stops the replay and identifies its position. The command needs a fresh output path and a local filesystem with hard links.

You can split or combine internal participants in one case this way. The check covers this particular history. It cannot combine two customers' logs or authorize a change to an external agreement. Use [process migrations](LANGUAGE.md#migrations) for a typed conversion of all old records.

## What survives failure

One post drains internal links in first-in, first-out order. A failed link, a forbidden state or budget exhaustion leaves the whole step uncommitted. A successful step saves its event and the information needed to reconstruct the pending requests in one file. The runtime uses a sibling lock file, a flushed temporary file, an atomic replacement and a directory flush. Use a local filesystem supporting these operations. Retry ambiguous failures with the same input ID and revision.

Every invocation replays the log and checks the flow and source hashes plus a checksum of the entries and results. A changed process, damaged log or failed replay stops the command. Keep the original sources and locks with the log. A checksum cannot prevent malicious edits or rollback to an older valid file. Back up the directory. The runtime replays the full history and rewrites it on each change. It is intended for small cases on one machine. It supplies no cluster coordination or automatic cutover of live workers.

## Reading exploration results

`V403` means the analysis ran out of budget. `V404` reports a forbidden combination and `V405` a rejected internal message. `V406` shows an unfinished configuration with no accepted offer. `V407` gives a repeatable cycle that can prevent completion. `V408` means an `accept` clause prevents a full flow comparison or a [closed graph certificate](VERIFICATION.md#check-a-specific-flow). `V409` reports a difference between two flows. An unreachable state is relative to the offered inputs and settled configurations.

The bound counts accepted external events. The analysis assumes an enabled step is taken while one exists. Rejections, elapsed time, timer delivery, acknowledgements and network behavior are outside that bound. Read [the verification notes](VERIFICATION.md#flows) before extending it to a real deployment.
