# Run a case and deliver work

A customer submits an order. The warehouse confirms stock, the bank confirms payment and the shop asks a courier to deliver. In this walkthrough you play each role. The commands save the case to a local file so you can stop and resume the order.

Each command starts a new program. Keep the same shell so the paths still refer to the same order.

In production, your application can [call generated Scala](host.md) with its own store. The local file is useful for small cases and replay.

## Restart a case

In an unpacked bundle, run the following commands. In a checkout use `./target/vow` instead.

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

The order is `FINISHED`. That means all the decisions have been made. The courier request `paid.1` still needs delivery. Compare these three actions.

| Action | What changes |
| --- | --- |
| `ack submit.1` | The worker records that it delivered the charge request. |
| `post` with `Payment.Bank.Paid` | The case learns the bank confirmed payment. |
| `ack paid.1` | The worker records delivery of the courier request. |

Leave `paid.1` pending for the claim example.

## Connect a worker

A **worker** picks up a request, delivers it and records the outcome. The local case commands track that work. Your application supplies the scheduler, clock, credentials and connection to the recipient.

Call the executable with argument arrays. Treat case files as private data. Never interpolate untrusted values into a shell command. Use a single case path and a stable external case identifier across workers.

1. Read `pending --ready` with the flow and case paths. Each `REQUEST` line gives the case-local request ID, earliest delivery time in Unix milliseconds and the typed payload. A `TIMER` line describes a scheduled event.
2. Send the pool, case identifier and request ID together as an idempotency key. A crash after delivery but before `ack` can cause a retry. The recipient must recognize that key and avoid doing the work twice. Reading pending work leaves it available to other workers.
3. After a temporary failure, call `defer` with the request ID and `--due` time. Run `ack` only after delivery. Repeated acknowledgements are safe.
4. Authenticate the sender in your adapter. Submit a typed response using `post` with a stable alphanumeric ID and the expected revision. Only accepted inputs advance the revision. Repeating an accepted input with its original revision returns `DUPLICATE`. A changed input under that ID fails. After `StaleRevision`, reload and decide if the event still applies.

Use `schedule` to persist a future event and `tick` to attempt the earliest due timer. Suppose a depot receipt is already in hand and a worker needs to queue it for processing. Try this in a separate case. The timestamp `0` makes the event immediately eligible.

```sh
demo=$(mktemp -d)/demo.log
./vow post "$flow" "$demo" --id submit --at 0 'Sale.Desk.Submit(order=@Blue)'
./vow schedule "$flow" "$demo" --id stock --due 0 'Stock.Depot.Held(order=@Blue)'
./vow tick "$flow" "$demo"
```

Only schedule a receipt if you already have trusted evidence. A timer alone cannot establish that the depot held stock. For business deadlines, schedule a clock event in a process with a [deadline](commitments.md#time-and-evidence). A worker must invoke `tick`. A due event can be rejected by the current state. The runtime records that attempt once without advancing the case revision.

### Reserve a delivery attempt

If workers can compete, claim the request before contacting the recipient. The following example uses the unacknowledged courier request from [Restart a case](#restart-a-case).

```sh
./vow claim "$flow" "$order" paid.1 --for 60000
```

The response includes a token, the absolute expiry in Unix milliseconds and the request. Pass that token to `ack` or `defer` using `--token N`. A 60-second claim lasts until the stated millisecond, exclusive. An expired claim can be replaced. A stale token cannot acknowledge or reschedule the replacement, even after restart. Once a request has been claimed, all subsequent attempts require a claim. Deferring it ends the current attempt. Repeating a successful acknowledgement is harmless.

Use a consistent clock. Claim tokens increase within a case and identify delivery attempts. Keep the same external idempotency key across attempts. A paused worker could still contact the recipient after its claim expires. The recipient must deduplicate or reject stale attempts.

## Change the participants in a live case

The [revised checkout](../examples/checkout/record.vow) moves the payment record into a separate [audit process](../examples/checkout/Audit.vow). A successful replay of a completed order could still miss a change that only affects orders awaiting payment. First compare all possible histories for these closed offers.

```sh
new=examples/checkout/record.vow
./vow explore "$new"
./vow diff "$flow" "$new"
```

```text
PASS  Checkout

The two flows give the same observable results.
Compared 5 reachable pairs of states across 3 inputs.
Checked all listed inputs.
```

The comparison checks the same external input on both versions after every reachable pair of states. It compares refusals, ordered requests, completion and protected records. Changing the admitted inputs, the public contract or the tokens of a protected participant stops the comparison.

For open flows use `vow diff old.vow new.vow --all-inputs`. Both versions must expose the same `accept` ports. Changing only a sample on one of those ports leaves the admitted inputs unchanged. A behavioral difference includes a shortest input history that exposes it. Internal state names can differ.

Shared resource names, limits and holder states must agree even if the current cases happen to use no capacity. A change produces `V409` on comparison. Local `upgrade` stops with `V414` if shared reservations, external requests or evidence requirements change. Before a host migrates such a model, stop old writers, reconcile all outstanding reservations and work identities, and check the new totals against the new limits. Route subsequent commands to the new model only after that succeeds.

With the completed `$order` case from [Restart a case](#restart-a-case), pause its workers and run the following commands.

```sh
./vow upgrade "$flow" "$new" "$order" --out "$order.next"
./vow pending "$new" "$order.next"
```

The new case contains the additional audit record. It retains the original event IDs, revision, delivery acknowledgements and scheduled work. Switch workers to the new flow and case file together. Keep the same external case identifier, and archive the old file. Running both copies could duplicate delivery.

`upgrade` replays the accepted history on both flows. It compares each result, issued work, completion status and the saved states of participants with commitments. Keep the flow name and external contract stable. The compiler compares the tokens of protected participants and their imports.

Formatting and comments can change. Source hashes still include every byte, so refresh any changed library locks and use the exact deployed version to read the old log. An incompatible record stops the replay and identifies its position. The command needs a fresh output path and a local filesystem with hard links.

You can split or combine internal participants in one case this way. The check covers this particular history. It cannot combine two customers' logs or authorize a change to an external agreement. Use [process migrations](migrations.md#migrations) for a typed conversion of all old records.

## What survives failure

One post drains internal links in first-in, first-out order. A failed link, a forbidden state or budget exhaustion leaves the whole step uncommitted. A successful step saves its event and the information needed to reconstruct the pending requests in one file. The runtime uses a sibling lock file, a flushed temporary file, an atomic replacement and a directory flush. Use a local filesystem supporting these operations. Retry ambiguous failures with the same input ID and revision.

Every invocation replays the log and checks the flow and source hashes plus a checksum of the entries and results. A changed process, damaged log or failed replay stops the command. Keep the original sources and locks with the log. A checksum cannot prevent malicious edits or rollback to an older valid file. Back up the directory.

The runtime replays the full history and rewrites it on each change. It is intended for small cases and pools. The budget limits the total number of entries in a pool.

Local locking coordinates processes on one machine. For applications on multiple machines, [protect the commit in the host](host.md#commit-a-transition) and coordinate the cutover of live workers.

## Run workers on separate machines

The example below uses Node.js 20 or later and the native `vow` executable. It uses built-in modules, so you can skip npm. The worker runs the same CLI commands you tried locally. A host in any language can follow the four steps below. Scala applications can also call the [generated decisions](host.md) directly.

The worker limits each output stream to 8 MiB. If the command exceeds that limit, the worker discards the proposal before it can commit. For larger responses, stream the result in your own adapter.

The file-based worker illustrates one possible protocol. It replaces a whole snapshot, including its history, on each update. For per-case storage use the [generated transition](host.md). To try the snapshot example, keep the authoritative bytes in a store that supports conditional writes. The [example worker](../examples/workers/transaction.mjs) accepts a host-provided `read` and `compareAndSwap`. Its [network test](../examples/workers/transaction.test.mjs) races two isolated workers against a temporary store.

1. Read the current bytes and their version together. Copy them unchanged to a private local file. For a new pool, leave the input path absent.
2. Run the desired case command with `--propose NEW_PATH`. A proposed change writes a fresh file and prints `PROPOSAL OLD_HASH NEW_HASH` before the tentative result. The hashes are SHA-256 over the exact bytes. A new input uses `absent`. A read or duplicate that changes nothing emits no proposal.
3. Check both hashes. Commit the entire new file only if the stored version still matches the one read, or if the new key is still absent. Use the store's atomic operation. A separate read followed by an unconditional write can lose an update.
4. Only use the result after that write succeeds. Discard a losing proposal, reload and reconsider the operation. For an ambiguous response, inspect the authoritative log and retry posts under their original IDs. If a claim response was lost, wait for expiry and reclaim. Never deliver a tentative request.

In the example, `read()` returns `undefined` for an absent pool and `{ bytes, version }` for an existing one. `compareAndSwap(expected, bytes)` returns `true` on success and `false` on conflict. A missing or ambiguous reply leaves the result unconfirmed. Keep version tokens unique even after a restore or deletion. A stale writer must never see its old version become current again.

### HTTP requirements

For an HTTP store, use [httpStore](../examples/workers/http.mjs) with an authenticated request function. Give each pool a stable URL. The server must read one current snapshot and apply [`If-Match`](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1) or [`If-None-Match`](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.2) atomically on the authoritative copy.

```js
import { httpStore } from "./examples/workers/http.mjs"
import { transact } from "./examples/workers/transaction.mjs"

const store = httpStore(poolURL, authenticatedFetch)
const result = await transact(store, "./vow", "examples/studio/batch.vow",
  "A", "post", ["--id", "open", "--at", "0", "Slot.Desk.Open"])
```

Return `404` only for an absent pool. An existing pool needs a strong `ETag` on every successful read. Assign a fresh tag for every write, even if the bytes repeat. Return `412` for conflicts and `200`, `201` or `204` only after committing. The client treats other write responses, including `202`, as unconfirmed.

### Test the store

Before connecting workers, run `await checkStore(httpStore(testURL, authenticatedFetch))` from [the contract test](../examples/workers/contract.mjs) against a **fresh disposable key**. It writes binary test data and leaves it there. It races creates and updates and checks that old versions stay invalid when earlier bytes return. Test outages and recovery on your own replicas too. A timeout can hide a successful write. After losing quorum, a backend that needs a majority must leave writes unconfirmed until it can establish their outcome.

Keep the storage version distinct from a case revision. Two cases competing for one press may both be at revision 1. Only one can replace the same pool snapshot. Your host supplies authenticated storage, trusted clocks, worker scheduling and delivery. A single shared snapshot serializes updates across its pool. Partition unrelated resources into independent pools.
