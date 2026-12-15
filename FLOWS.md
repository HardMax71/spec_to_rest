# Coordinate payment and stock

A sale needs two confirmations. The depot can reserve stock while the customer is paying. Either answer can arrive first. Only the second confirmation should release the order to the courier.

## Check both orders of arrival

The [checkout flow](examples/checkout/shop.vow) connects three ordinary decisions. Each `use` reads a sibling file of the same name, such as [Payment.vow](examples/checkout/Payment.vow). Each participant has its own saved state in this case. All three use the same [order identity](examples/checkout/Shop/Types.v1.vow).

```sh
./vow explore examples/checkout/shop.vow
```

```text
TERMINATES | Checkout | 5 configurations | 3 offers | closed inputs | at most 3 accepted external events
```

The five configurations are a fresh case, a case waiting for both confirmations, either of the two confirmations alone and the completed case. Delete the last `offer` in a copy beside the original. Run `explore` on that copy to see a sequence that reaches a deadlock.

- `link Sale.Billing.Collect -> Payment.Billing.Collect` passes a request to another participant as an event. Field names and types must match. Across participants, import each field type from the same pinned library. A linked event can only come from inside the flow.
- `finish` names one or more final states separated by `|`. A finished participant rejects further input. A final state cannot carry an outstanding commitment.
- `avoid Sale.Sent and Payment.Waiting` forbids that combination at the end of an external step. An attempted violation aborts the step.
- `offer` supplies a concrete external event. The checker tries every offer at every unfinished configuration, including repeats. For a closed flow these are the only external inputs.
- To allow other payloads, declare an inlet such as `accept Sale.Desk.Submit` before the offers. The runtime checks each new payload against its declared type. Include at least one `accept` or `offer` in each flow.

Use one case per order. When a participant keeps a [receipt journal](JOURNAL.md), connect its outgoing requests using `journal` in place of `finish`.

### Connect a receipt journal

A warehouse expects five crates. A dock worker counts two, then corrects the entry to one. The final receipt has to cover four crates. A stale receipt for three must leave stock unchanged.

```text
edition 1
flow Receiving {
  use Inbound journal
  use Inventory finish Posted

  link Inbound.Inventory.Release -> Inventory.Dock.Release
  accept Inventory.Dock.Release
}
```

[Build the warehouse flow](examples/receiving/stock.vow) with `vow build examples/receiving/stock.vow`. The two participants share [the same types](examples/receiving/Warehouse/Types.v1.vow). Connect every request of a journal source to an accepted input. Journal sources take posts from the host. A flow link cannot write directly to their state.

Call `ReceivingFlow.post_Inbound(book, state, post)` with a post constructed by `ReceivingFlow.P_Inbound.Journal`. On success, reserve capacity and commit the returned book, flow state and ordered work in one transaction. Refusal leaves both inputs untouched. The [compiled example](modules/driver/src/test/resources/FlowApi.scala) exercises a correction and retries. Authenticate the author and route journal traffic through this method. Calling `decide` on a downstream event directly assumes the host already has trustworthy evidence.

The compiler checks the journal process and the downstream flow separately. Its completion bound counts only downstream events. No bound applies to the number of earlier corrections. Keep the journal history with the case and use the [journal converter](JOURNAL.md) for a changed journal. The local case commands model the downstream side only.

## Check every admitted input

In the [payment flow](examples/checkout/payments.vow), both example events use `@Blue`. A mistaken rule that accepted another order's receipt could pass a test that only ever mentions Blue.

```sh
payments=examples/checkout/payments.vow
./vow explore "$payments"
./vow explore "$payments" --all-inputs
./vow verify "$payments" 'AF(finished)' --all-inputs
```

The first run says `SAMPLES ONLY`. It tries the two offers. The second covers every order ID on both `accept` ports, including a receipt for a different order. It reports seven configurations and six representative events. The third checks eventual completion along every path of accepted inputs. An incorrect receipt is rejected and leaves the case unchanged. To check a specific receipt rule, put an `expect` in the [participant](examples/checkout/Payment.vow).

The checker can reuse names because an ID only matters while a participant remembers it or an offer mentions it. A failure shows concrete values you can replay. If an open flow has no offers, use `--all-inputs` from the start. Read [how the compiler chooses values](VERIFICATION.md#covering-open-inputs) for the limits on numbers and timestamps.

### Compare times across events

In the [appointment flow](examples/appointments/room.vow), admission records `at` and a later start reports `now`. The [process](examples/appointments/Visit.vow) accepts a start at or after admission. The two ports admit any valid millisecond value.

```sh
visits=examples/appointments/room.vow
./vow explore "$visits" --all-inputs --any-cases
./vow verify "$visits" 'AF(finished)' --all-inputs
```

Each appointment needs at most three accepted events. A waiting patient already occupies a room when they need a nurse. The first command checks whether sharing those resources could leave a group stuck. The second checks every accepted path for one patient. Both include the largest timestamp. Requiring a strictly later start would leave a patient admitted at that instant waiting forever.

Read [how time comparisons work](VERIFICATION.md#ordered-timestamps-across-events) for the reduction and its budget limits.

### Follow a history backward

An [archive search](examples/archive/history.vow) starts at a cursor. Each page must move to an earlier instant. An end marker can finish the search at any point.

```sh
archive=examples/archive/history.vow
./vow explore "$archive" --all-inputs --any-cases --budget 1000
./vow verify "$archive" 'AF(finished)' --all-inputs --budget 1000
```

The longest search starts at the largest instant, visits every earlier millisecond and ends. Including the opening and end events, the bound is `9223372036854775809` per case. The [timestamp rank](VERIFICATION.md#count-long-runs-without-expanding-them) proves this without visiting each instant. If a page may repeat its cursor, the same search can run forever.

## Share one resource

A studio prints a cover and an insert on the same press. The operator chooses which to print first. The second job must wait for a receipt from the first. The [batch](examples/studio/batch.vow) uses two instances of [the same job](examples/studio/Job.vow).

```text
use Slot finish Complete
use Job as Cover finish Done
use Job as Insert finish Done
```

`Cover` and `Insert` have independent states. Links address each instance by its local name. [Slot](examples/studio/Slot.vow) decides which job may print. The rule `avoid Cover.Printing and Insert.Printing` checks that they never both hold the press after an accepted input.

```sh
batch=examples/studio/batch.vow
log=$(mktemp -d)/press.log
./vow explore "$batch"
./vow post "$batch" "$log" --case A --at 0 --id open 'Slot.Desk.Open'
./vow post "$batch" "$log" --case A --at 1 --id choose 'Slot.Desk.Choose(first=Insert)'
./vow post "$batch" "$log" --case A --at 2 --id insert 'Insert.Press.Printed'
./vow post "$batch" "$log" --case A --at 3 --id cover 'Cover.Press.Printed'
```

The example simulates receipts. In a live system the worker must associate each receipt with the correct job and request. The checker explores both orders and finds a bound of four accepted inputs. The following declaration gives the press one slot across every case in this file.

```text
capacity Press 1 when Cover.Printing | Insert.Printing
```

Each participant in one of these states uses one slot. A transition that releases one job and starts the next takes effect atomically. Use a positive integer limit. A finish state cannot hold capacity. A step that would exceed capacity by itself fails with `V404`. If another case holds the needed slot, `V411` leaves the whole step uncommitted. A blocked timer stays queued.

Try opening case `B` in the same file immediately after `A` chooses the insert. Use the same first two posts with `--case B`. The second post for `B` should fail until both jobs in `A` are finished. Retry the failed post with the original ID and revision. The two cases have independent input IDs, work queues, timers and revisions.

A flow with a capacity declaration requires `--case ID` on every case command except `upgrade`, which upgrades the entire file. IDs contain 1 to 80 ASCII letters or digits. Use one file per pool, one flow per pool and a stable external identity for the pool. Independent files cannot enforce a shared limit. The limit applies to committed states. A machine that runs without authorization or an adapter that reports a false receipt can violate the physical limit.

## Check every finite batch size

A batch that finishes on its own can still block another batch. For instance, two jobs can each hold one machine while waiting for the other. To look for such a failure without guessing a case count, run the following command.

```sh
./vow explore "$batch" --any-cases
```

Here every job holding the press can advance without taking another slot. A single batch needs at most four accepted events. For any finite number `N` of fresh batches, all finish within `4 * N` accepted events. The result assumes the pool stops admitting new cases and takes an enabled step whenever one exists. It gives no deadline in seconds.

For a more general resource policy, the compiler [checks smaller pools for a blocking group](VERIFICATION.md#completion-for-every-finite-pool). A failure shows the case numbers and events that led to it. Both methods support [`--proof`](VERIFICATION.md#completion-for-every-finite-pool). Combine `--any-cases` with `--all-inputs` for open ports. Use a fixed `--cases N` for questions about particular cases or the order of events.

## Keep a rule with the flow

A sale has two payments. Both can be waiting at once. If they use the last two terminals, another sale has to wait for a terminal to become free. [The instalments flow](examples/checkout/instalments.vow) names the two obligations and checks both claims.

```text
use Payment as Deposit, Balance finish Done
capacity Terminal 2 when Deposit.Waiting | Balance.Waiting
```

Each name gets its own state, inputs, requests and pending commitment. A receipt addressed to `Deposit` cannot settle `Balance`. Give each payment a distinct reference. The list is fixed when you compile. For a changing number of independent payments, use separate case identities.

Place checks after the offers, inside the flow.

```text
check EF(Deposit.Waiting and Balance.Waiting)
check 2 cases AG((Deposit.Waiting[1] and Balance.Waiting[1]) implies not Deposit.Waiting[2])
```

The first check rules out a misleading success in which the first case never needs both terminals. The second requires that whenever it uses both, the second case has no deposit waiting on a terminal. The compiler tries every ordering of accepted inputs for those **two** cases. It checks completion separately for every finite number of cases during `check` and `build`.

```sh
./vow check examples/checkout/instalments.vow
./vow build examples/checkout/instalments.vow --proof
```

Raise the limit to three. The second check now fails with a history that reaches the conflicting state. A `check` tests what the rules permit. The reservation at commit time enforces the limit. The compiler blocks an incompatible comparison if a declared check disappears or changes. A proof build writes a numbered Isabelle theory per check alongside the completion certificate.

## Check a property over time

Suppose the operator always prefers covers. Can a queued insert wait forever? To check the policy, include both batches in the same model. Each batch starts fresh and can receive every offered input. The checker tries every order of accepted inputs across the two cases. Capacity can block an input until another case releases its slot.

```sh
./vow explore "$batch" --cases 2
./vow verify "$batch" 'AG(Insert.Queued[2] implies AF(Insert.Done[2]))' --cases 2
./vow verify "$batch" 'AG(not (Cover.Printing[1] and Insert.Printing[2]))' --cases 2
```

Both properties hold for this model. The first asks whether every path out of every queued state eventually completes the insert. The second asks whether the two jobs ever occupy the press together. Try `EF(Cover.Printing[1] and Insert.Printing[2])`. It asks for an example of that conflict and returns `V413 FALSE`.

`--cases 2` covers two fixed cases, including all 33 reachable configurations of this batch model. A completed case stays completed. A third customer arriving later needs a different model. The eight-event bound counts accepted inputs across both cases. It says nothing about minutes spent waiting for the press or how soon a worker retries.

### Read the query

Each property starts at the fresh configuration. `A` means every possible path. `E` means at least one path. For example, `EF(finished)` asks whether a case can finish. `AF(finished)` asks whether it must finish. A retry loop can make the first true and the second false.

| Query | Meaning |
| --- | --- |
| `AX(p)`, `EX(p)` | All or some immediate successors satisfy `p`. |
| `AF(p)`, `EF(p)` | On all or some paths, `p` holds now or at a later step. |
| `AG(p)`, `EG(p)` | On all or some paths, `p` holds now and at every later step. |
| `AU(p, q)`, `EU(p, q)` | On all or some paths, `q` must occur, and `p` must hold at each earlier step. |
| `AG(EF(finished))` | After any accepted history there is still a way to finish. |
| `EF(deadlock)` | Some history reaches an unfinished state with no accepted input. |

State names take a one-based case index, such as `Cover.Printing[1]`. You can omit it for a single case. `finished` applies to the whole pool, `finished[1]` applies to one case and `deadlock` always applies to the pool. Boolean operators bind from strongest to weakest in the order `not`, `and`, `or`, `implies`. Parenthesize nested implications.

A configuration with no accepted successor repeats itself for the purposes of a query. It keeps its finish or deadlock status. The checker makes no fairness assumption. A possible retry forever counts as a path even if some other input could finish the case. Time without an accepted input, deliveries and storage transactions are outside the model.

`V412` indicates a malformed property or unknown reference. `V413` reports a false property. Where a single path explains a result, the report includes inputs or a repeatable cycle. Some answers depend on an entire set of paths. `--proof` exports a [machine-checkable result](VERIFICATION.md#verify-a-temporal-query) for a true property. Include `--all-inputs` if the flow has any `accept` ports.

## Embed a flow in your application

Two orders can each have the right revision and still compete for the last press. The [printing flow](examples/studio/batch.vow) declares who occupies it. Your application decides which orders share a physical press and how to commit a reservation.

```sh
./vow inspect examples/studio/batch.vow --requirements
./vow build examples/studio/batch.vow --out out
```

The build produces `PrintBatchFlow.scala` and `PrintBatchFlowChecks.scala`. The first file needs only the Scala 3 standard library. The second contains tests. You can regenerate it separately with `emit-tests`. Keep different versions in separate output directories.

A call to `decide` takes the state of **one case** and a typed event. For example, open a batch and prepare to print its cover.

```scala
import vow.generated.flows.PrintBatchFlow as Batch

val opening = Batch.Event.To_Slot(Batch.P_Slot.Event.Desk_Open)
val cover = Batch.Event.To_Slot(
  Batch.P_Slot.Event.Desk_Choose(Batch.P_Slot.Part.Cover)
)
val proposal = for
  opened <- Batch.decide(Batch.State(), opening)
  ready  <- Batch.decide(opened.next, cover)
yield ready
```

This example evaluates two events in memory. In an application, commit each accepted event before using its result. The second proposal contains the next participant states, a change from zero to one unit of `Press`, and one request for the cover printer. Internal events have already run in queue order. `finished(state)` tests the declared finish states. A finished case can still have work awaiting delivery.

The return type is `Either[Failure, Transition]`. A refusal leaves the current state intact. Distinguish an ordinary `Rejected` from an input outside the flow, a rejected internal message, a forbidden state or budget exhaustion. None of these authorizes a partial commit. Use `pending(state)` or `transition.commitments` to see the obligations still open.

### Commit a transition

1. Give the command a stable identity within its case. Check for an earlier acceptance **before** checking the revision. Return the recorded outcome for an identical retry. Refuse a different input or expected revision under that identity.
2. Check that the stored case still has the revision and model you evaluated. The generated `model` value identifies the linked flow. Protect this check through commit so a concurrent change or a previous deployment cannot overwrite the result.
3. For each resource, use the current total across the cases sharing it, including this case's old contribution. `transition.reserve(totals)` returns updated totals or `None` if a count is missing, inconsistent or over the limit. For a single resource, `resource.reserve(used)` applies the same check. With one free press, the first reservation changes zero to one. The second must now see one and fail. A calculation on a stale read provides no protection.
4. Commit the new state, next revision, command identity and input, resource changes and ordered requests together. Preserve any evidence needed for later corrections. On conflict, discard the proposal and reload. If a reply is lost, reconcile the original command before trying again.
5. Deliver confirmed requests only. Use a stable combination of business scope, case, command and one-based request position when retrying delivery. A recipient may need to deduplicate a request or provide a way to look up its outcome. An acknowledgement of delivery cannot establish that the business action succeeded.

A host can use a guarded update in a SQL transaction, conditional writes across keys, or an append against an expected stream revision. Whichever mechanism you choose must protect every affected case and resource together. Appending independently to two order streams alone cannot enforce the press limit. The [proof](VERIFICATION.md#host-commits) explains the assumption.

### Test a host

Run the generated checks as an ordinary Scala main class during development. For example, from a directory containing the two generated sources, use the following command.

```sh
scala-cli run PrintBatchFlow.scala PrintBatchFlowChecks.scala --main-class vow.generated.flows.PrintBatchFlowChecks
```

This checks generated decisions against up to 128 samples from the interpreter. It includes fixed offers and up to four representative inputs per open port, subject to the budget. It checks refusal codes, next states, obligations, completion, resource use and ordered requests. Use `explore` and `verify` to analyze the full input domain. Before writing either file, `build` checks completion with the same scope as `explore --all-inputs --any-cases`. A reachable deadlock, a cycle or an inconclusive analysis stops generation. This counts accepted events. The host still has to arrange delivery. Add `--proof` to export the population certificate for Isabelle.

To test your implementation, call `PrintBatchFlowChecks.checkHost(() => freshProbe())`. Implement the generated `Probe` in your own test suite. Each call to the factory needs an isolated, disposable environment with delivery paused. The tests issue writes.

| Method | What the test needs |
| --- | --- |
| `submit` | Submit a typed post and report acceptance, duplicate or refusal. |
| `race` | Submit both posts concurrently and return results in argument order. |
| `read` | Project a case into its revision, typed state and ordered pending work. A fresh key starts at revision zero with empty state and work. |
| `loseReply` | Interrupt a submission so the caller receives no confirmation. Exercise failures before and after commit. |
| `restart` | Restart the component under test and let any uncertain command settle before the next read. |
| `close` | Release the test environment, including on failure. |

The tests check same-revision conflicts, reuse of command identities, recovery after an unknown outcome and competition between cases. The return value counts cross-case races. Zero means the generated samples found no suitable pair. Add custom scenarios for larger groups, failover or timing behavior. Passing tests gives evidence about those executions only.

## Restart a case

The remaining CLI examples use local files for development, inspection and replay. Applications embedding the generated Scala can use their own records and transactions.

In a source checkout, use `./target/vow`. In a bundle, use `./vow`. Choose a new case file in a private local directory. Each line below starts a new process.

```sh
flow=examples/checkout/shop.vow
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

This example exercises delivery using the local case commands. Your application supplies the scheduler, clock, credentials and integration code.

Call the executable with argument arrays. Treat case files as private data. Never interpolate untrusted values into a shell command. Use a single case path and a stable external case identifier across workers.

1. Read `pending --ready` with the flow and case paths. Each `REQUEST` line gives the case-local request ID, earliest delivery time in Unix milliseconds and the typed payload. A `TIMER` line describes a scheduled event.
2. Use the pool, case identifier and request ID together as the external idempotency key. A crash between delivery and `ack` can cause another delivery attempt. Use an idempotent recipient. Reading pending work does not reserve it.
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

### Reserve a delivery attempt

If workers can compete, claim the request before contacting the recipient. The following example uses the unacknowledged courier request from [Restart a case](#restart-a-case).

```sh
./vow claim "$flow" "$order" paid.1 --for 60000
```

The response includes a token, the absolute expiry in Unix milliseconds and the request. Pass that token to `ack` or `defer` using `--token N`. A 60-second claim lasts until the stated millisecond, exclusive. An expired claim can be replaced. A stale token cannot acknowledge or reschedule the replacement, even after restart. Once a request has been claimed, all subsequent attempts require a claim. Deferring it ends the current attempt. An acknowledgement of completed work is harmless.

Use a consistent clock. Claim tokens increase within a case and identify delivery attempts. Keep the same external idempotency key across attempts. A paused worker could still contact the recipient after its claim expires. The recipient must deduplicate or reject stale attempts.

### Run workers on separate machines

The example below uses Node.js 20 or later and the native `vow` executable. It uses built-in modules, so you can skip npm. The worker runs the same CLI commands you tried locally. A host in any language can follow the four steps below. Scala applications can also call the [generated decisions](#embed-a-flow-in-your-application) directly.

The worker limits each output stream to 8 MiB. If the command exceeds that limit, the worker discards the proposal before it can commit. For larger responses, stream the result in your own adapter.

The file-based worker illustrates one possible protocol. It replaces a whole snapshot, including its history, on each update. For per-case storage use the [generated transition](#embed-a-flow-in-your-application). To try the snapshot example, keep the authoritative bytes in a store that supports conditional writes. The [example worker](examples/workers/transaction.mjs) accepts a host-provided `read` and `compareAndSwap`. Its [network test](examples/workers/transaction.test.mjs) races two isolated workers against a temporary store.

1. Read the current bytes and their version together. Copy them unchanged to a private local file. For a new pool, leave the input path absent.
2. Run the desired case command with `--propose NEW_PATH`. A proposed change writes a fresh file and prints `PROPOSAL OLD_HASH NEW_HASH` before the tentative result. The hashes are SHA-256 over the exact bytes. A new input uses `absent`. A read or duplicate that changes nothing emits no proposal.
3. Check both hashes. Commit the entire new file only if the stored version still matches the one read, or if the new key is still absent. Use the store's atomic operation. A separate read followed by an unconditional write can lose an update.
4. Only use the result after that write succeeds. Discard a losing proposal, reload and reconsider the operation. For an ambiguous response, inspect the authoritative log and retry posts under their original IDs. If a claim response was lost, wait for expiry and reclaim. Never deliver a tentative request.

In the example, `read()` returns `undefined` for an absent pool and `{ bytes, version }` for an existing one. `compareAndSwap(expected, bytes)` returns `true` on success and `false` on conflict. A missing or ambiguous reply leaves the result unconfirmed. Keep version tokens unique even after a restore or deletion. A stale writer must never see its old version become current again.

For an HTTP store, use [httpStore](examples/workers/http.mjs) with an authenticated request function. Give each pool a stable URL. The server must read one current snapshot and apply [`If-Match`](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1) or [`If-None-Match`](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.2) atomically on the authoritative copy.

```js
import { httpStore } from "./examples/workers/http.mjs"
import { transact } from "./examples/workers/transaction.mjs"

const store = httpStore(poolURL, authenticatedFetch)
const result = await transact(store, "./vow", "examples/studio/batch.vow",
  "A", "post", ["--id", "open", "--at", "0", "Slot.Desk.Open"])
```

Return `404` only for an absent pool. An existing pool needs a strong `ETag` on every successful read. Assign a fresh tag for every write, even if the bytes repeat. Return `412` for conflicts and `200`, `201` or `204` only after committing. The client treats other write responses, including `202`, as unconfirmed.

Before connecting workers, run `await checkStore(httpStore(testURL, authenticatedFetch))` from [the contract test](examples/workers/contract.mjs) against a **fresh disposable key**. It writes binary test data and leaves it there. It races creates and updates and checks that old versions stay invalid when earlier bytes return. Test outages and recovery on your own replicas too. A timeout can hide a successful write. After losing quorum, a backend that needs a majority must leave writes unconfirmed until it can establish their outcome.

Keep the storage version distinct from a case revision. Two cases competing for one press may both be at revision 1. Only one can replace the same pool snapshot. Your host supplies authenticated storage, trusted clocks, worker scheduling and delivery. A single shared snapshot serializes updates across its pool. Partition unrelated resources into independent pools.

## Change the participants in a live case

The [revised checkout](examples/checkout/record.vow) moves the payment record into a separate [audit process](examples/checkout/Audit.vow). A successful replay of a completed order could still miss a change that only affects orders awaiting payment. First compare all possible histories for these closed offers.

```sh
new=examples/checkout/record.vow
./vow explore "$new"
./vow diff "$flow" "$new"
```

```text
PRESERVED | Checkout | 5 reachable pairs | 3 offers | closed inputs
```

The comparison checks the same external input on both versions after every reachable pair of states. It compares refusals, ordered requests, completion and protected records. A change to the set of admitted inputs, a public contract or a participant with commitments stops the comparison. For open flows use `vow diff old.vow new.vow --all-inputs`. Both versions must expose the same `accept` ports. Changing only a sample on one of those ports leaves the admitted inputs unchanged. A behavioral difference includes a shortest input history that exposes it. Internal state names can differ.

Shared resource names, limits and holder states must agree even if the current cases happen to use no capacity. A change produces `V409` on comparison. Local `upgrade` stops with `V414` if shared reservations, external requests or evidence requirements change. Before a host migrates such a model, stop old writers, reconcile all outstanding reservations and work identities, and check the new totals against the new limits. Route subsequent commands to the new model only after that succeeds.

With the completed `$order` case from [Restart a case](#restart-a-case), pause its workers and run the following commands.

```sh
./vow upgrade "$flow" "$new" "$order" --out "$order.next"
./vow pending "$new" "$order.next"
```

The new case contains the additional audit record. It retains the original event IDs, revision, delivery acknowledgements and scheduled work. Switch workers to the new flow and case file together. Keep the same external case identifier, and archive the old file. Running both copies could duplicate delivery.

`upgrade` replays the accepted history on both flows. It compares each result, issued work, completion status and the saved states of participants with commitments. The flow name, external contract and tokens of protected participants and their imports must stay stable. Formatting and comments can change. Source hashes still include every byte, so refresh any changed library locks and use the exact deployed version to read the old log. An incompatible record stops the replay and identifies its position. The command needs a fresh output path and a local filesystem with hard links.

You can split or combine internal participants in one case this way. The check covers this particular history. It cannot combine two customers' logs or authorize a change to an external agreement. Use [process migrations](LANGUAGE.md#migrations) for a typed conversion of all old records.

## Convert cases in your application

Suppose an auditor needs a record of every paid order. Checkout now passes the payment receipt through a new participant. Old orders can already be paid, have items reserved, or both. Build the new flow and ask for a converter.

```sh
old=examples/checkout/shop.vow
new=examples/checkout/record.vow
./vow build "$new" --out out
./vow emit-migration "$old" "$new" --out out
```

Compile `CheckoutFlowMigration.scala` and `CheckoutFlowMigrationChecks.scala` with `CheckoutFlow.scala`. Run `CheckoutFlowMigrationChecks.verify()`. The converter contains the prior types under `Previous`. Verify that the deployment you are reading matches `fromHash`. The converter checks the destination against `toHash`.

For closed flows with up to 256 reachable state pairs, `state(saved)` returns a new state when the old state identifies exactly one reachable destination. Two different histories can leave the same old record and different audit records. In that case the answer is `None`. Open inputs and larger comparisons always use replay. The limit controls the size of the generated table. The compiler still checks the entire relation within the analysis budget.

Use `replay(saved, accepted)` with the complete accepted event history in order. It runs both flows, checks the work they would issue and checks the old final state against the supplied snapshot. It returns the new state without delivering work. A snapshot alone cannot authenticate its history. Preserve command identities and revisions. Convert queued inputs with `event` and outstanding work with `request`. Keep delivery identities and acknowledgements. Stop if a conversion returns `None`.

### Change a shared limit

Lowering a limit from three to one may leave two active reservations. Ordinary comparison and conversion reject this change. Pass `--reconcile` to `emit-migration` to check the other behavior separately. An explicit `RECONCILE` result requires a coordinated cutover.

Fence old writers. Convert every active case sharing the resource and call `reconcile` with a stream of the converted states, once per case. It returns the new totals or `None` if a limit is exceeded. Resolve excess reservations before retrying. Commit the totals and switch writers to the new model together. The host must supply a consistent and complete view, including every relevant tenant or partition. The converter reads no storage.

## What survives failure

One post drains internal links in first-in, first-out order. A failed link, a forbidden state or budget exhaustion leaves the whole step uncommitted. A successful step saves its event and the information needed to reconstruct the pending requests in one file. The runtime uses a sibling lock file, a flushed temporary file, an atomic replacement and a directory flush. Use a local filesystem supporting these operations. Retry ambiguous failures with the same input ID and revision.

Every invocation replays the log and checks the flow and source hashes plus a checksum of the entries and results. A changed process, damaged log or failed replay stops the command. Keep the original sources and locks with the log. A checksum cannot prevent malicious edits or rollback to an older valid file. Back up the directory. The runtime replays the full history and rewrites it on each change. It is intended for small cases and pools. The budget limits the total number of entries in a pool. Local locking coordinates processes on one machine. For applications on multiple machines, [protect the commit in the host](#commit-a-transition) and coordinate the cutover of live workers.

## Reading exploration results

`V403` means the analysis ran out of budget, including during timestamp refinement. `V404` reports a forbidden combination and `V405` a rejected internal message. `V406` shows an unfinished configuration with no accepted offer. `V407` gives a repeatable cycle that can prevent completion. `V408` means the selected command needs complete inputs or has no sample offers. Use `--all-inputs` for open ports. `V409` reports a difference between two flows. An unreachable state is relative to the offered inputs and settled configurations.

The bound counts accepted external events. The analysis assumes an enabled step is taken while one exists. Rejections, elapsed time, timer delivery, acknowledgements and network behavior are outside that bound. Read [the verification notes](VERIFICATION.md#flows) before extending it to a real deployment.
