# Coordinate payment and stock

The [checkout example](handoffs.md) needs two confirmations. The bank may confirm payment before the warehouse reserves stock, or the warehouse may reply first. In either order, the sale should produce exactly one dispatch request once both replies arrive.

A **flow** connects processes. In this example the sale, payment and stock processes each remember their part of one order. Together those records form a **case**. A **pool** is a set of cases that share a resource limit.

## Check both orders of arrival

Run the [checkout flow](../examples/checkout/shop.vow) from the unpacked bundle.

```sh
./vow explore examples/checkout/shop.vow
```

```text
PASS  Checkout

The case finishes within 3 accepted external events.
No deadlocks or endless loops found.

Explored 5 reachable states and 3 inputs for 1 case.
Checked all listed inputs.
```

The five states cover a fresh case, a case waiting for both confirmations, either confirmation alone and the completed case. The bound counts accepted events. A real bank could still take hours to reply.

To see why those five configurations are enough, read the [full file](../examples/checkout/shop.vow) in declaration order.

| Declaration | What it means in checkout |
| --- | --- |
| `use Payment finish Done` | Load [Payment.vow](../examples/checkout/Payment.vow) beside the flow. Payment has its own saved state and stops in `Done`. |
| `link Sale.Billing.Collect -> Payment.Billing.Collect` | Deliver the sale's request to Payment internally. Outside callers cannot post to this linked input. |
| `avoid Sale.Sent and Payment.Waiting` | Abort the whole step if it would end with a shipment awaiting payment. |
| `offer Payment.Bank.Paid(order = @Blue)` | Try this concrete event in every unfinished configuration, including repeats. |

A `finish` clause may list several states separated by `|`. Finished participants refuse new inputs and cannot hold a commitment or capacity. Linked fields need matching names and types. Import shared types from the [same pinned library](../examples/checkout/Shop/Types.v1.vow).

Try deleting the last `offer` in a copy beside the original. Run `explore` again. The depot can no longer confirm stock, and the checker shows the inputs that lead to a deadlock.

## Choose the scope

| Command | What it covers |
| --- | --- |
| `explore` | The fixed offers for one fresh case. |
| `explore --all-inputs` | Every admitted value, including any open input port. |
| `explore --cases 2` | Both cases and every ordering of accepted inputs, using the offers unless you add `--all-inputs`. |
| `explore --any-cases` | Completion for every finite number of cases. Add `--all-inputs` for open ports. |
| `check` or `build` | Completion for all admitted inputs and any finite population, plus each declared property at its specified case count. |

A bound counts **accepted external events**. It assumes someone takes an enabled step whenever one exists. It says nothing about minutes spent waiting or whether an outside service ever replies.

## Check every admitted input

An `offer` fixes the input and its values. To admit any well-typed payload, add `accept Sale.Desk.Submit` before the offers. Each flow needs at least one `accept` or `offer`.

In the [payment flow](../examples/checkout/payments.vow), both example events use `@Blue`. A mistaken rule that accepted another order's receipt could pass a test that only ever mentions Blue.

```sh
payments=examples/checkout/payments.vow
./vow explore "$payments"
./vow explore "$payments" --all-inputs
./vow verify "$payments" 'AF(finished)' --all-inputs
```

The first run says `LIMITED` because it tries only the two offers. The second covers every order ID on both `accept` ports, including a receipt for a different order. It reports seven configurations and six representative events. The third checks eventual completion along every path of accepted inputs. An incorrect receipt is rejected and leaves the case unchanged. To check a specific receipt rule, put an `expect` in the [participant](../examples/checkout/Payment.vow).

The checker can reuse names because an ID only matters while a participant remembers it or an offer mentions it. A failure shows concrete values you can replay. If an open flow has no offers, use `--all-inputs` from the start. Read [how the compiler chooses values](inputs.md#covering-open-inputs) for the limits on numbers and timestamps.

### Compare times across events

In the [appointment flow](../examples/appointments/room.vow), admission records `at` and a later start reports `now`. The [process](../examples/appointments/Visit.vow) accepts a start at or after admission. The two ports admit any valid millisecond value.

```sh
visits=examples/appointments/room.vow
./vow explore "$visits" --all-inputs --any-cases
./vow verify "$visits" 'AF(finished)' --all-inputs
```

Each appointment needs at most three accepted events. A waiting patient already occupies a room when they need a nurse. The first command checks whether sharing those resources could leave a group stuck. The second checks every accepted path for one patient. Both include the largest timestamp. Requiring a strictly later start would leave a patient admitted at that instant waiting forever.

Read [how time comparisons work](inputs.md#ordered-timestamps-across-events) for the reduction and its budget limits.

### Follow a history backward

An [archive search](../examples/archive/history.vow) starts at a cursor. Each page must move to an earlier instant. An end marker can finish the search at any point.

```sh
archive=examples/archive/history.vow
./vow explore "$archive" --all-inputs --any-cases --budget 1000
./vow verify "$archive" 'AF(finished)' --all-inputs --budget 1000
```

The longest search starts at the largest instant, visits every earlier millisecond and ends. Including the opening and end events, the bound is `9223372036854775809` per case. The [timestamp rank](inputs.md#count-long-runs-without-expanding-them) proves this without visiting each instant. If a page may repeat its cursor, the same search can run forever.

## Share one resource

A studio prints a cover and an insert on the same press. The operator chooses which to print first. The second job must wait for a receipt from the first. The [batch](../examples/studio/batch.vow) uses two instances of [the same job](../examples/studio/Job.vow).

```text
use Slot finish Complete
use Job as Cover finish Done
use Job as Insert finish Done
```

`Cover` and `Insert` have independent states. Links address each instance by its local name. [Slot](../examples/studio/Slot.vow) decides which job may print. The rule `avoid Cover.Printing and Insert.Printing` checks that they never both hold the press after an accepted input.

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

Try opening case `B` in the same file immediately after `A` chooses the insert. Repeat the first two posts with `--case B` instead of `--case A`. The second post for `B` should fail until both jobs in `A` are finished. Retry the failed post with the original ID and revision. The two cases have independent input IDs, work queues, timers and revisions.

A flow with a capacity declaration requires `--case ID` on every case command except `upgrade`, which upgrades the entire file. IDs contain 1 to 80 ASCII letters or digits. Use one file per pool, one flow per pool and a stable external identity for the pool. Independent files cannot enforce a shared limit.

The limit applies to committed states. A machine that runs without authorization or an adapter that reports a false receipt can violate the physical limit.

## Check every finite batch size

A batch that finishes on its own can still block another batch. For instance, two jobs can each hold one machine while waiting for the other. To look for such a failure without guessing a case count, run the following command.

```sh
./vow explore examples/studio/batch.vow --any-cases
```

Here every job holding the press can advance without taking another slot. A single batch needs at most four accepted events. For any finite number `N` of fresh batches, all finish within `4 * N` accepted events. The result assumes the pool stops admitting new cases and takes an enabled step whenever one exists. It gives no deadline in seconds.

For a more general resource policy, the compiler [checks smaller pools for a blocking group](flow-checks.md#completion-for-every-finite-pool). A failure shows the case numbers and events that led to it. Both methods support [`--proof`](flow-checks.md#completion-for-every-finite-pool). Combine `--any-cases` with `--all-inputs` for open ports. Use a fixed `--cases N` for questions about particular cases or the order of events.

## Keep a rule with the flow

A sale has two payments. Both can be waiting at once. If they use the last two terminals, another sale has to wait for a terminal to become free. [The instalments flow](../examples/checkout/instalments.vow) names the two obligations and checks both claims.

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
batch=examples/studio/batch.vow
./vow explore "$batch" --cases 2
./vow verify "$batch" 'AG(Insert.Queued[2] implies AF(Insert.Done[2]))' --cases 2
./vow verify "$batch" 'AG(not (Cover.Printing[1] and Insert.Printing[2]))' --cases 2
```

Both properties hold for this model. The first asks whether every path out of every queued state eventually completes the insert. The second asks whether the two jobs ever occupy the press together. Try `EF(Cover.Printing[1] and Insert.Printing[2])`. It asks for an example of that conflict and returns `ERROR V413`.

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

`V412` indicates a malformed property or unknown reference. `V413` reports a false property. Where a single path explains a result, the report includes inputs or a repeatable cycle. Some answers depend on an entire set of paths. `--proof` exports a [machine-checkable result](flow-checks.md#verify-a-temporal-query) for a true property. Include `--all-inputs` if the flow has any `accept` ports.

## Reading exploration results

| Code | What to check |
| --- | --- |
| `V403` | The analysis could not finish. Check whether the report mentions the work budget, input ranges, time comparisons or a TLC failure. |
| `V404` | A step violates a constraint or exceeds capacity by itself. |
| `V405` | An internal message was rejected. Check both ends of the link. |
| `V406` | An unfinished case has no accepted next step. Replay the history and check the available inputs. |
| `V407` | A cycle can prevent completion. Find the event that repeats. |
| `V408` | The command needs complete inputs or has no samples. Use `--all-inputs` for open ports. |
| `V409` | Two flows differ. Review the external contract and the first differing step. |

If the report says a state is unreachable, check which inputs and completed steps the search covered. [How flow verification works](flow-checks.md#flows)

## Run the flow

[Try a local case](workers.md) to watch pending work survive a restart. To use your own storage and delivery system, [embed the generated flow](host.md). If a count can be corrected after entry, [connect a receipt journal](host.md#connect-a-receipt-journal).
