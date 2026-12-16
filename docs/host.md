# Embed a flow in your application

Two orders can both be ready for the same printing press. The generated code can tell you that either order needs the press. Your application, called the **host**, has to reserve it for just one of them.

This walkthrough uses the [printing flow](../examples/studio/batch.vow). The flow declares which states occupy a press. Your application decides which orders share a physical press and saves each reservation with the order.

## Evaluate one case

```sh
./vow inspect examples/studio/batch.vow --requirements
./vow build examples/studio/batch.vow --out out
```

`PrintBatchFlow.scala` contains the decision and needs only the Scala 3 standard library. `PrintBatchFlowChecks.scala` contains its tests. Regenerate just the tests with `emit-tests`. Keep each version in its own directory.

`decide` takes the state of **one case** and an event. It returns a proposed change. Calling it alone does not reserve the press. For example, open a batch and prepare to print its cover.

```scala
import vow.generated.flows.PrintBatchFlow as Batch

val opening = Batch.Event.DeskOpen
val cover = Batch.Event.DeskChoose(Batch.Part.Cover)
val proposal = for
  opened <- Batch.decide(Batch.State(), opening)
  ready  <- Batch.decide(opened.next, cover)
yield ready
```

This example evaluates two events in memory. In an application, commit each accepted event before using its result. The second proposal contains the next participant states, a change from zero to one unit of `Press`, and one request for the cover printer. Internal events have already run in queue order. `finished(state)` tests the declared finish states. A finished case can still have work awaiting delivery.

The return type is `Either[Failure, Transition]`. A refusal leaves the current state intact. Distinguish an ordinary `Rejected` from an input outside the flow, a rejected internal message, a forbidden state or budget exhaustion. None of these authorizes a partial commit. Use `pending(state)` or `transition.commitments` to see the obligations still open.

## Read the generated API

Start with `Event`, `Request` and `decide`. Only inputs declared by `accept` or `offer` appear in `Event`. For a fixed offer, `allows` also checks the payload. A value can be valid for its type and still fall outside the offer. Messages between participants stay private. `Request` contains only the work the host can receive.

For example, the [checkout flow](../examples/checkout/shop.vow) shares one imported `Order` across three participants. Either confirmation can arrive first. Both must match the order before the flow requests dispatch.

```scala
import vow.generated.flows.CheckoutFlow as Checkout

def submit(order: Checkout.Order): Either[Checkout.Failure, Checkout.Transition] =
  Checkout.decide(Checkout.State(), Checkout.Event.DeskSubmit(order))
```

`Checkout.Order(raw)` returns `None` for an empty identifier. This fixture only offers `@Blue`. Inspect the sale with `transition.next.sale` and match its value against `Checkout.SaleState`. When several participants use the same port, the generated case includes the participant name, as in `Batch.Event.CoverPressPrinted` and `Batch.Event.InsertPressPrinted`.

**Upgrading an existing host?** Regenerate the flow, checks and any migration together. Replace participant wrappers such as `Event.To_Slot(P_Slot.Event.Desk_Open)` with `Event.DeskOpen` and `state.s_Slot` with `state.slot`. The Scala API changed. The flow digest identifies the model, so it cannot detect changes to a host codec that stores Scala class names or enum ordinals. Check those mappings before deploying.

## Commit a transition

Treat a successful decision as a proposal until your store accepts it. Check the following inside one transaction or an equivalent conditional update.

1. **Look for a retry first.** Identify each command within its case. Return the recorded outcome for the same accepted input and expected revision. Refuse a different input or revision under that ID.
2. **Check the version.** The stored revision and generated `model` must still match the values you read. Otherwise discard the proposal and reload.
3. **Reserve capacity.** Pass current pool totals, including this case's old contribution, to `transition.reserve(totals)`. For one resource use `resource.reserve(used)`. Stop on `None`. A count is missing, inconsistent or over the limit.
4. **Save everything together.** Write state, next revision, command ID and input, resource totals, evidence and ordered requests. On conflict, reload. If the reply was lost, find out whether the original command committed before retrying.
5. **Deliver only committed requests.** Use the same business scope, case, command and one-based request position on every retry. The recipient must deduplicate or let you look up the outcome. A delivery acknowledgement alone cannot establish that the business action succeeded.

For example, the first writer takes press usage from zero to one. The second must now see one and fail. Independent appends to two order streams could both see zero. Choose a SQL transaction, conditional write or expected stream revision that protects **all** the affected cases and resources. [Assumptions behind the commit proof](preservation.md#host-commits)

## Test a host

Run the generated checks from the same directory as the build command.

```sh
scala-cli run out/PrintBatchFlow.scala out/PrintBatchFlowChecks.scala \
  --scala 3.6.3 -deprecation -feature -Wunused:all -Werror --server=false --jvm system \
  --main-class vow.generated.flows.PrintBatchFlowChecks
```

These tests compare up to 128 interpreter samples with generated Scala. They use fixed offers and up to four representatives per open port, subject to the budget. They compare refusals, next states, obligations, completion, resource use and ordered requests. On a mismatch, the check prints the event sequence, the first field that differs and its expected and actual values.

The [completion check](flows.md#choose-the-scope) runs before the compiler writes either file. A reachable deadlock, cycle or inconclusive result blocks generation. A passing build alone cannot test your transaction implementation.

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

## Connect a receipt journal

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

[Build the warehouse flow](../examples/receiving/stock.vow) with `vow build examples/receiving/stock.vow`. The two participants share [the same types](../examples/receiving/Warehouse/Types.v1.vow). Connect every request of a journal source to an accepted input. Journal sources take posts from the host. A flow link cannot write directly to their state.

Call `ReceivingFlow.postInbound(book, state, post)` with a post constructed by `ReceivingFlow.Inbound.Journal`. On success, reserve capacity and commit the returned book, flow state and ordered work in one transaction. Refusal leaves both inputs untouched. The [compiled example](../modules/driver/src/test/resources/FlowApi.scala) exercises a correction and retries. Authenticate the author and route journal traffic through this method. Calling `decide` on a downstream event directly assumes the host already has trustworthy evidence.

The compiler checks the journal process and the downstream flow separately. Its completion bound counts only downstream events. No bound applies to the number of earlier corrections. Keep the journal history with the case and use the [journal converter](journal.md) for a changed journal. The local case commands model the downstream side only.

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
