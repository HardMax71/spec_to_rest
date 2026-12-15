# Edition 1

All source files use `.vow`. The compiler recognizes a process by its `process` declaration, a library by its shared declarations, a flow by `edition 1 flow` and a migration by the arrow between version numbers. A history starts with an event, `in` or `history`. Comments may precede any of these. Generated locks record hashes and stay beside the source. Capitalized names identify types, ports and alternatives. Lowercase names identify fields and their local bindings. Names contain ASCII letters and digits, beginning with a letter. Use `//` for a comment. Whitespace has no semantic role. See the [complete grammar](modules/syntax/src/main/antlr4/Vow.g4).

## A complete process

```text
edition 1
module Shop.Review version 1
key Claim
type Cents = Int[1..50000]

source Desk = Open(amount: Cents, limit: Cents)
source Inspector = Passed | Failed
sink Ledger = Pay(amount: Cents)

process Refund by Claim {
  state Pending(amount: Cents, limit: Cents) | Review | Requested | Declined
  start Desk.Open(amount, limit) -> Pending(amount, limit)
  in Pending(amount, limit) {
    on Inspector.Passed when amount < limit -> Requested emit Ledger.Pay(amount)
      else -> Review
    on Inspector.Failed -> Declined
    expect Inspector.Passed when amount == limit -> Review
  }
  otherwise reject OutOfOrder
}
```

The desk captures the limit when a claim opens. A later policy change cannot alter this stored value. At exactly the limit the claim must go to review. Try changing `<` to `<=`.

## Types and names

- `edition 1` selects the grammar. Module versions are positive integers. A dotted module name and the process name identify the decision across releases.
- `key Claim` introduces a distinct identity type. Its constructor accepts nonempty strings. Keys of the same type support equality and inequality. The host chooses which case an event concerns and supplies its saved state.
- `instant Time` declares a distinct type of Unix timestamps in milliseconds, from `0ms` to `9223372036854775807ms`. Compare two fields of the same instant type with any comparison operator. Use concrete timestamps only in examples and histories. The host supplies all timestamps used by the decision.
- `Int[1..50000]` includes both endpoints. Bounds and literals are nonnegative 32-bit integers. Two named ranges have distinct types even when their bounds coincide. An integer literal takes its type from a field and must lie in range.
- `source` lists the events the host can supply. `sink` lists requests the host can receive. A declaration gives the field names, types and public field order.
- A pattern binds every named field once. `revision as reply` introduces a new local name. In a result, `revision = reply` assigns that value. A bare field uses its own name. Bindings and assignments may be written in any order.

## Calculations and structured values

The [packing process](examples/packing/v2.vow) sets the work route from the unit count. A worker can record a fee up to ten cents. A reading of nine cents incurs a one-cent charge. A reading of ten cents must take the rejection branch.

```text
type Fee = decimal[0.00..0.10]
type Label = optional[Gift | Return]
type Steps = sequence[Wrap | Print, 2]
```

- A decimal range uses a fixed scale of one to nine places. Use exactly that many digits after the decimal point in both bounds and all literals. The representation is a nonnegative 32-bit integer in minor units. For this range, the generated Scala constructor `Fee(9)` means `0.09`. There is no implicit rounding or conversion between currencies.
- An optional choice holds either `[]` or a single value such as `[Gift]`. A bounded sequence holds zero to the declared maximum of 1 through 32 items. `[Print, Wrap]` and `[Wrap, Print]` differ. Repeated items are allowed. Each declaration defines its own named set of at least two alternatives. Compare these fields with `==` or `!=`.
- In Scala, the generated item enums are `Item_Label` and `Item_Steps`. The constructors take `Option[Item_Label]` and `List[Item_Steps]` respectively. The outer `Option` returned by a constructor indicates whether the supplied value is valid.

A result field can copy an input, supply a literal, select between two values or calculate one result. These are valid assignments in the example.

```text
route = if units > 3 then Line else Desk
fee = fee + 0.01
```

Both branches must have the destination type. The condition uses one ordinary comparison. Use `+` or `-` for integers and decimals. Integer fields also support `*`. Both operands must have the destination type and each literal must fit its range. Nested calculations, arithmetic inside guards, division and decimal multiplication are outside this edition. Examples and traces supply concrete values.

`V211` identifies an out-of-range result and shows the input and calculation in minor units. The verifier checks the entire affected numeric domain. Keep arithmetic ranges small. `V202` is an inconclusive result, including for an experimental build where arithmetic safety is unresolved.

## Named choices

A desk can send notices by email, letter or app. Only app notices can use a short preview. The [delivery library](examples/notices/Notice/Delivery.v2.vow) defines the available channels and formats.

```text
type Channel = App | Email | Letter
type Format = Brief | Full
```

Declare at least two distinct capitalized names separated by `|`. Each field carries one member of its declared type. In the [notice process](examples/notices/v2.vow), the guard gets the type of `App` from `channel`. The assignment gets the type of `Brief` from the destination field.

```text
on Desk.Shorten when channel == App -> Pending(channel, format = Brief)
  else -> reject FullTextRequired
```

Use `==` or `!=` to compare choices. Two types may both have a member called `Full`. You cannot copy a field of one type into a field of the other. The compiler rejects unknown members with `V116` and lists the valid names. Numeric positions and ordering comparisons have no meaning for choices.

The checker considers every member, including those absent from the guards. A local `else` or the process default handles the remaining cases. Adding a member can therefore change which inputs reach a rejection. Write an `expect` for any outcome you need to guarantee.

## Local libraries

The [returns process](examples/store/return.vow) starts with these imports.

```text
edition 1
module Store.Returns version 1

import Store.Types version 1 { Receipt, Branch, Cents as Price }
import Store.Counter version 1 { Counter as Desk }
import Store.Books version 1 { Ledger }
```

The compiler looks for [`Store/Types.v1.vow`](examples/store/Store/Types.v1.vow) next to the process file. Each dot starts a directory or file name. The last name takes the suffix `.v1.vow`. The module and version inside the file must match.

```text
edition 1
module Store.Types version 1

key Receipt
key Branch
type Cents = Int[1..1000000]
```

A library may import another library. All paths start at the directory containing the process, including imports inside a library. The compiler stays within this directory and reads local files only. Each build can use one version of each module. Cycles fail with the import path in the diagnostic.

Put imports after the header and before declarations. Name each module once per file and list each selection once. A library exports its own keys, instant types, integer types, named choices, sources and sinks. Imported names stay private to that file. Library declarations share one namespace. Use `as` to avoid a name collision.

For example, [`Store.Counter`](examples/store/Store/Counter.v1.vow) imports `Branch` and `Cents` to describe `Counter.Open`. Selecting `Counter as Desk` brings in every event and its field types. To declare a state using those types, select them directly from `Store.Types`. The compiler knows that `Desk.Open` supplies the exact type that the state calls `Price`. Another library's `Cents` would be a different type, even with identical bounds.

### Reviewing changes

Run `vow inspect file.vow` to see the resolved types, ports and hashes. Review the library sources, then run `vow lock file.vow`. Commit the resulting `file.vow.lock` with the sources. The lock pins every direct and indirect dependency. A process without imports needs no lock.

If the lock is missing or stale, inspection prints `UNLOCKED`. Commands that verify the process stop with `V126`, including experimental builds. Locking checks names and types. Run `vow check` afterwards to verify behavior. Each process has its own lock, so accepting changes for one leaves the others untouched.

Keep released library files available for old processes. To introduce version 2 of `Store.Types`, add `Store/Types.v2.vow` with a matching header. Update the imports in every dependent library on the new process's import path. Give those libraries new versions too if old processes still use them. Compare the old and new processes with `vow diff`.

## Choosing an outcome

`start` applies to a case with no saved state. An `in` block selects an existing state. Each `on` handler selects one event. Use `when` with `==`, `!=`, `<`, `<=`, `>` or `>=`. Join comparisons with `and`. At least one operand must be a field. All guards on a state and event must be disjoint. Source order gives no priority.

A matching move returns the next state and zero or more `emit` requests in written order. `reject Reason` preserves the previous state and requests nothing. A local `else` covers the complement of the guard on that event. A required `otherwise reject Reason` handles every remaining decoded input. Each declared event must appear in a real handler or the opening rule.

An `expect` clause uses the same patterns and guard syntax. For **every** matching combination of fields, the selected outcome must match its state, requests in order, and rejection reason. An impossible guard is an error. Add expectations for both required work and forbidden work. A check cannot discover a business requirement that nobody supplied.

## Commitments

An approved credit remains due until the bank confirms payment. A transfer request, a retry and an escalation can all happen in between. The [credit process](examples/credits/v2.vow) declares what must remain true across those events.

```text
commitment Reimburse {
  issue on Desk.Approve
  keep account, amount
  pending Due | Escalated
  settle on Bank.Paid
}
```

Place the declaration after the process and before any named examples. It constrains the handlers. The saved state holds the terms, so the host can recover the outstanding duties after a restart.

- `issue on Desk.Approve` requires the opening event on a fresh case to establish the duty. To issue it later, write a clause such as `issue in Review on Manager.Approve`. Every well-typed input on that route must succeed. The same issue event in any other state must be rejected.
- `keep` names one or more immutable terms. Each name must identify exactly one field of the issuing state or event. Every pending state and the receipt must have fields with those same names and types. They can have other fields in any order.
- `pending` lists the states where the duty is outstanding. The issuing state must be outside this list. Ordinary events can move an open case between pending states, provided the terms stay equal. They cannot silently create or clear a duty.
- `settle on Bank.Paid` requires the handler to leave the pending states when all fields in `keep` match. To record a specific outcome, write `settle on Bank.Paid into Paid`. The `Paid` state must then retain the terms. A mismatched receipt or a receipt with no open duty must be rejected. A request to a sink cannot serve as a receipt.

Use an authoritative issue event. If the business can decline a request, distinguish the request from the approval. Each declaration tracks one outstanding duty per case. Several duties can be open at once. Each requires a separate receipt event. Receipt events cannot also issue duties.

`vow inspect` shows the inferred types. A missing, ambiguous or mistyped term gives `V128`. A violating transition gives `V210` with the state, event and required behavior. `vow run` reports pending duties after every step, including rejections.

### Time and evidence

In the credit example the host decides when a payment is overdue. The compiler can check what happens on `Clock.Overdue`, but has no dates to compare. When timing is part of the policy, supply the due time at issue and declare how to judge the evidence.

The [delivery process](examples/deliveries/v2.vow) receives both the time the courier signed and the time the desk observed the signature. The contract uses the signature time.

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

`V130` reports an invalid deadline declaration. `V210` shows a violating input. The host computes due dates, schedules and delivers checks, and decides which timestamps to trust. The compiler neither reads a clock nor assumes that readings increase or that a signature predates its observation.

The host must authenticate receipts, correlate the case and deduplicate deliveries. If a case can issue another duty after settlement, include a fresh identifier in the protected terms so that an old receipt cannot settle a new duty. The host also owns any business calendar and allocation of one receipt across multiple cases.

### Partial fulfillment and cancellation

A depot accepts an order for 12 units. Four ship before the customer asks to cancel. Three more ship while the shop waits for confirmation. Five remain. The [order process](examples/orders/v2.vow) makes the depot authoritative for the quantity left to ship and a separate ledger authoritative for restoring credit.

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

Use a separate source event for each evidence role. Name the fulfillment state with `into` or use the two deadline outcomes. A partial report preserves the due time and any escalation. Cancellation and compensation states retain the terms in effect at confirmation, including the balance, total and due time. Give each outcome a distinct state outside the issue and pending states. Later transitions must preserve that state and its protected fields, except when the matching compensation receipt closes the credit duty.

`compensate` supports one follow-up duty for the same terms and units. The compiler checks the transfer and the receipt. An `expect` rule in the example separately requires `emit Accounts.Restore(order, units)` on confirmation. The host must persist the state and requests together and deliver them safely. A request by itself never proves the ledger applied a credit.

`V131` reports invalid lifecycle declarations. `V210` shows an input that violates one. Try replacing `left < units` with `left <= units` in a progress handler to see a duplicate report.

### Amendments, corrections and reversals

A [journal](JOURNAL.md) ties changes to the reports that justified them. Declare at most one journal after the commitments and before the examples. Choose a commitment with `partial`, a key type for entry IDs and a declared source for each operation. The quantity range must start at one. Use separate quantity fields for other commitments.

```text
journal Produce by EntryId {
  amend by Desk
  correct by Press
  reverse by Press
}
```

Only a pending duty can change. `amend` replaces the total and preserves the amount already fulfilled. `correct` replaces the credit from one accepted progress report. `reverse` withdraws its current credit permanently. The balance must stay positive and no greater than the total. These operations preserve the pending state, other fields and previous entries. They request no work. Use the normal receipt to settle the duty.

A named `history` starts with an empty journal. Each post begins with a unique entry ID or a retry of an earlier ID, followed by `at` and the expected revision. A successful post increments the revision by one. A rejection leaves the journal unchanged. Every post in a named history needs an expected answer.

```text
history Recheck {
  @start at 0 Desk.Start(job = @Book, planned = 12)
    -> Printing(job = @Book, planned = 12, left = 12)
  @first at 1 Press.Count(job = @Book, left = 8)
    -> Printing(job = @Book, planned = 12, left = 8)
  @fix at 2 correct @first by Press to 2
    -> Printing(job = @Book, planned = 12, left = 10)
}
```

Try this with [the printing process](examples/printing/v2.vow). An [external journal trace](examples/printing/recount.vow) uses `history { ... }` without a name. Answers are optional there. The output shows each post, result, revision and pending duties. A plain event trace can exercise the handlers alone, but it cannot reconstruct a journal from a saved balance.

`V132` reports invalid journal declarations or unknown sources. `V133` reports a revision outside the nonnegative signed 64-bit range. See the [recount guide](JOURNAL.md#choose-who-can-change-the-record) for rejections during replay.

## Named examples and event histories

A handler's `expect` states a rule for every matching input. A named `expect` after the process records a concrete sequence for one case. Here the approval is delivered twice. The second delivery must leave the case closed to further payments.

```text
expect RepeatedApproval {
  in Review(amount = 5000)
  Manager.Approve -> Requested emit Refunds.Pay(amount = 5000)
  Manager.Approve -> reject OutOfOrder
}
```

This example uses [the returns process](examples/refunds.vow). Example names must be unique within the file. Start from a fresh case by omitting `in`, or supply a fully populated state with `in`. Each example starts independently.

- Supply every field by name. Use a named choice such as `Letter`, an integer within its declared range, a timestamp such as `1700000000000ms` or a symbolic key such as `@A12`. Keys contain one or more ASCII letters or digits after `@`. Reusing the same key of a given type refers to the same identity within the example. Choose fictional values since the compiler prints them in diagnostics and embeds them in generated tests.
- Give every event an answer after `->`. A move states the complete next state and all requested work in order. A rejection names the reason, keeps the state and requests nothing.
- `vow check` replays each named example. Error `V208` identifies the first failing step in each example and shows both answers. `vow build` includes the examples in the generated tests. `vow diff` replays the prior examples against a candidate and reports added, edited or removed examples for review.

For exploration, pass a separate [event history](examples/refund-events.vow) to `vow run`. Use the same body without the `expect Name` header and braces. Answers are optional in a history. Leave one out to see what the current decision would do.

```text
in Pending(amount = 5000, limit = 5000)
Inspector.Passed
Manager.Approve -> Requested emit Refunds.Pay(amount = 5000)
Manager.Approve -> reject OutOfOrder
```

The output shows the prior state, event, result and handler line. `else` points to the handler whose guard failed. `otherwise` means no handler selected an answer. `vow run` keeps the replay in memory and never delivers requests. Add `--explain` to an ordinary event replay to see each tested guard and the source line for the result. Journal histories show their recorded outcomes. Use the same process revision as the saved data.

## Connected processes

A [flow file](FLOWS.md) links sink requests to source events. Use `vow explore file.vow` to check offers for deadlocks and cycles. Add [`--all-inputs`](FLOWS.md#check-every-admitted-input) to cover the full types of open ports. The same file drives `post`, `pending`, `claim`, `ack`, `defer`, `schedule` and `tick`. A [capacity limit](FLOWS.md#share-one-resource) coordinates multiple cases. Separate workers can [prepare a conditional write](FLOWS.md#run-workers-on-separate-machines). See [the worker contract](FLOWS.md#connect-a-worker) for event identities, revisions and retry behavior.

## Running the compiler

| Command | Behavior |
| --- | --- |
| `vow fmt file.vow [--check]` | Print formatted source. With `--check`, report any difference and exit with status 1. Neither mode edits the file. |
| `vow inspect file.vow` | Resolve types and show fields, handlers, commitments, journal policy, expectations and default coverage without enumerating inputs. |
| `vow lock file.vow` | Record the versions and SHA-256 hashes of the resolved libraries next to the process. |
| `vow check file.vow` | Check process rules and expectations, resolve a library or verify a flow for all inputs and every finite pool. A history or migration on its own gets a syntax check. Use `run` or `diff --migration` for the full check. |
| `vow verify file.vow PROPERTY [--cases N] [--all-inputs] [--proof]` | Check a [temporal property](FLOWS.md#check-a-property-over-time) for a fixed number of cases. False properties return status 1. |
| `vow explore file.vow [--cases N] [--all-inputs] [--proof]` | Show deadlocks, cycles or an event bound. Use `--proof` to export a [certificate](VERIFICATION.md#check-a-specific-flow) for a complete graph. Replace `--cases N` with [`--any-cases`](FLOWS.md#check-every-finite-batch-size) to check every finite pool. |
| `vow diff old.vow new.vow [--all-inputs]` | Compare all reachable pairs of states for the same inputs. A difference returns status 1. |
| `vow upgrade old.vow new.vow case.log --out new.log` | Replay one [saved case](FLOWS.md#change-the-participants-in-a-live-case) under the proposed wiring and retain the original. |
| `vow run file.vow [events.vow] [--explain]` | Verify the process, then show its named examples or simulate an external history in memory. |
| `vow diff old.vow new.vow` | Check both programs, compare schemas and show representative changes for compatible states. Argument order determines the direction. |
| `vow diff old.vow new.vow --migration file.vow` | Check that translating old cases preserves each decision. |
| `vow emit-migration old.vow new.vow [--reconcile] [-o directory]` | Derive a [flow converter](FLOWS.md#convert-cases-in-your-application) from both flows. |
| `vow emit-migration old.vow new.vow file.vow [-o directory]` | Repeat the migration check and write a Scala converter with its tests if it passes. |
| `vow build file.vow [-o directory] [--proof]` | Write a Scala 3 decision or flow and its tests in `out` or the given directory. The long option is `--out`. For flows, `--proof` exports a completion certificate. For processes, it saves a `.vowsrc` snapshot and an [Isabelle check of the handlers and generated decision](VERIFICATION.md#check-the-emitted-decision). It also adds the optional [native branch selector](VERIFICATION.md#check-native-branch-selection) and its proof. |
| `vow build file.vow --experimental` | Generate a separately named experimental module without tests. An analysis budget may remain unresolved if handler selection is unambiguous. Syntax errors, type errors and detected violations still fail. |
| `vow emit-tests file.vow [-o directory]` | Regenerate the decision or flow tests. A regular build already includes them. |

`fmt`, `check` and `inspect` accept `--stdin`. Supply the original path as well. The compiler reads the declarations to determine the source kind. The path locates local libraries and locks. The [editor](editor/README.md) uses this interface for unsaved changes.

`fmt` accepts processes, libraries, flows, migrations and event histories. It preserves comments, including non-ASCII text, and checks that the tokens still match. Run it before locking a library or starting a durable case. Even a whitespace change affects a pinned hash.

Commands that verify a process accept `--budget N`, a positive bound on the number of representative inputs per analysis. The default is 200000. Exhaustion leaves a required check unresolved and blocks production output. Raising the budget increases potential work. Named examples and journal histories share a separate allowance of the same size, counted in steps. Each external history also has that step limit. Exceeding it reports `V207`.

Exit status 0 means success, including an ordinary policy change. Status 1 reports a failed check, including a flow difference, invalid case operation or formatting mismatch. Status 2 indicates incorrect command usage. Status 3 means the analysis was inconclusive. Status 4 reports a driver failure such as a missing file. Diagnostics use ASCII, a stable code and a one-based location for source errors.

## Migrations

A library renames `Borrowed` to `Active` and starts counting renewals. A book returned yesterday may still be waiting for staff to put it back. Include the old request in the [migration file](examples/loans/upgrade.vow) so it survives the upgrade.

```text
edition 1
module Library.Loans version 1 -> 2

process Loan {
  state Borrowed(book, days) -> Active(period = days, copy = book, renewals = 0)
  source Desk.Return(book) -> Desk.CheckIn(copy = book)
  sink Shelf.Store(book) -> Inventory.Restock(copy = book)
}
```

The header names both versions in increasing order. Both files must declare the same module, process and key type. The compiler checks each file separately before checking the mapping.

- Use `state` for persisted states, `source` for old events and `sink` for pending requests. Each rule maps one old alternative to one new alternative in the same category.
- Omit a rule when the name, declaring port, field names, order and named types are unchanged. Here `Closed` and `Desk.Open` carry over automatically. An empty process body requests this check for every alternative.
- Bind every old field once. Use `book as id` to rename a binding. Supply every new field once. A bare name copies the same field. Use `copy = id` to change the name or `renewals = 0` to set a numeric default.
- Copy every old field to at least one field of the same named type. The new domain must contain the old one. Integer constants must fit the target range. Keys and instants must come from fields of the same named type.
- Changing a type alias changes the generated Scala API. Supply a migration even when all alternatives can carry over automatically. Changing the library that declares a port requires explicit mappings for its alternatives. Moving a type to a different module changes its identity. Edition 1 cannot convert between distinct named types.
- Give distinct old alternatives distinct destinations. You can initialize additional fields with a conditional or a calculation. The [packing migration](examples/packing/upgrade.vow) derives the new route from the old unit count. Calculations must fit for every possible old record. The original fields must still be copied intact. A migration cannot perform external lookups or combine multiple cases.

A migration fails if **any** decision on the old inputs changes, including a decision without an `expect` rule. Ordinary `diff` allows policy changes outside protected commitments, expectations and examples when schemas match. To review a policy change separately, first migrate the records with equivalent rules, then compare the policy revision using ordinary `diff`. [How the check works](VERIFICATION.md#checking-a-migration)

### Preserving a commitment

Keep its name, protected fields in declaration order, issue event and receipt event stable. The [credit migration](examples/credits/upgrade.vow) maps an old pending state to a renamed one. Its new fields must still carry the original terms. A change that silently removes a duty, creates one on existing records or substitutes a different receipt reports `BROKEN COMMITMENT` and blocks converter generation. The compiler checks these conditions even when every handler produces the same output as before.

For a deadline, preserve the boundary, clock event and reading, trusted receipt field and recorded outcomes. The [delivery upgrade](examples/deliveries/upgrade.vow) renames the overdue state and reorders its fields. Swapping the signature and observation times would change the business meaning even though both have type `Time`. The compiler rejects that mapping.

The [order upgrade](examples/orders/upgrade.vow) renames the state awaiting credit and reorders its fields. It must preserve the order, original total and current balance separately. The comparison also protects the progress source, cancellation eligibility and authority, compensation name and evidence, and which states record each outcome.

A journal upgrade must preserve its commitment, ID type, source names and identities, and authority for each operation. Keep every event on its original source. Map each adjustable quantity exactly once in pending states. A second copy could fall out of date after a correction. The compiler blocks dropping a journal or adding one to an existing duty with no receipt history. See [how to upgrade a live case](JOURNAL.md#upgrade-a-live-case).

### Adding a choice

[Version 1](examples/notices/v1.vow) supports `Email` and `Letter`. [Version 2](examples/notices/v2.vow) adds `App` and records a format. The [migration](examples/notices/upgrade.vow) preserves the channel and supplies `Full` for both saved states and queued requests.

```text
state Pending(channel) -> Pending(channel, format = Full)
sink Outbox.Send(channel) -> Outbox.Send(channel, format = Full)
```

Preserve decimal scale when widening a range. Optional choices and sequences can gain members, and sequence bounds can increase. Changing an optional choice into a sequence changes the type.

Reordering members preserves their meaning. Adding a member changes the public schema and requires a migration for comparison. An empty mapping body suffices when every old record carries over unchanged. Removing or renaming a member in a stored state, event or request fails with `V307`, even if none of the examples used that member.

### Using a converter

Run [the library example](README.md#upgrade-cases-already-in-progress). Compile the converter with the new decision module. The converter contains `Previous`, a set of typed constructors for the old data. You can decode a saved loan without linking the old decision code. For a journaled process, `Previous` also includes the old decision so it can replay accepted inputs.

```scala
import vow.generated.Library.Loans.LoanMigrationV1ToV2 as Upgrade

val active =
  for
    book <- Upgrade.Previous.BookId("B12")
    days <- Upgrade.Previous.Days(14)
    loan <- Upgrade.state(Upgrade.Previous.State.Borrowed(book, days))
  yield loan
```

Use `key`, `state`, `event` and `request` to convert values. There is no `request` method if the old process has no sinks. Each returns an `Option`. Stop on `None` and keep the original record. In particular, never pass a failed state conversion to `decide` as a fresh case. Check the stored version against `fromVersion` before decoding. The converter checks the target decision's version, verification label and source hash. Build both files together from the same revision. A comment or line ending change also produces a new hash.

The converter performs no I/O. The host must preserve case identity, pending request IDs, order and delivery status, and commit the converted data and version together. Translating an old request does not authorize sending it again.

## Generating tests

Each checked build writes two files. Compile the test file with the code it exercises and run its `main` method, or call `verify()` from your own test runner. Keep the `Checks.scala` files out of the application.

| Command | Application file | Test file |
| --- | --- | --- |
| [Build the refund decision](README.md#check-the-compiled-decision) | `RefundDecision.scala` | `RefundDecisionChecks.scala` |
| [Generate the loan converter](README.md#upgrade-cases-already-in-progress) | `LoanMigrationV1ToV2.scala` | `LoanMigrationV1ToV2Checks.scala` |

Each decision exposes its SHA-256 digest in `sourceHash`. A standalone process uses the hash of its source file. A process with imports also covers the [resolved dependencies](VERIFICATION.md#static-checks). Compare it with the output of `vow inspect`. A converter exposes `fromHash`, `toHash` and `mappingHash` for the two programs and the migration file. These hashes cover the UTF-8 input including whitespace. They detect stale combinations of generated files. They cannot authenticate the compiler, the generated code or the executable.

The migration suite also needs the new `LoanDecision.scala`. It checks both version numbers, verifies the converted records and replays old decisions. All suites check the target decision's version and verification label. A mismatch fails the run. Use a separate output directory per version.

The decision test budget includes every named step, all representative inputs from `check` and one input per state and event pair handled solely by the default rejection. Migration tests count the old named steps, the inputs from the comparison, one replay per skipped default pair, two case keys and each distinct record tested directly. See [how records are chosen](VERIFICATION.md#checking-generated-code).

If generation exceeds `--budget`, the command reports `V206` with exit status 3 and leaves earlier files in place. The compiler stages both files before replacing either one. Each replacement is atomic individually. After an interrupted write, rerun the command before using the pair.

## Calling a decision from Scala

The generated decision contains every type it uses. You can compile it without the library files. A selected type uses its local name, subject to the usual Scala name escapes. A type available only through a port gets a qualified name such as `Imported_Store_Types_Cents`. Each generated decision owns its opaque Scala types. A host passing data between decisions must construct values for the receiving decision.

The freight decision lives in `QuoteDecision`. Each constructor returns `Some` for a valid value and `None` for an empty key or an out-of-range number.

```scala
import vow.generated.Freight.Desk.QuoteDecision

val opened =
  for
    places <- QuoteDecision.Places(2)
    cents  <- QuoteDecision.Cents(12500)
  yield QuoteDecision.decide(None, QuoteDecision.Event.Desk_Open(places, cents))
```

Pass `None` for a new case or `Some(savedState)` for an existing one. Invalid input skips the call. A valid event can still produce a business rejection.

The generated [opaque types](https://docs.scala-lang.org/scala3/reference/other-new-features/opaques-details.html) let you use a checked amount as an `Int` and a checked key as a `String`. For example, a caller can pass `quote.cents` directly to a function expecting an `Int`. Scala rejects a raw `Int` or a `Places` value where `Cents` is required. Arithmetic produces an ordinary number, so check the result before passing it back.

A choice becomes a Scala enum. Use the generated case directly.

```scala
import vow.generated.Notice.Desk.NoticeDecision as Notice

val opened = Notice.decide(None, Notice.Event.Desk_Open(Notice.Channel.Letter))
```

Store the member name when persisting a choice. Adding a member can change the numeric positions in the generated enum.

An instant constructor such as `DeliveryDecision.Time(1700000000000L)` accepts a Scala `Long` and returns `None` for negative values. A checked timestamp can be passed directly to a function taking a `Long`. The host can recover the original due time from a pending commitment when rescheduling checks after a restart.

A process with commitments also exposes a `Commitment` enum and `pending(state)`. Query the committed state, or keep the prior state after a rejection. For example, this function retrieves the open credit from a saved case.

```scala
import vow.generated.Billing.Credits.CreditDecision as Credit

def outstanding(saved: Credit.State): List[Credit.Commitment] =
  Credit.pending(saved)
```

Fields keep their source names. The generator prefixes conflicting field names with `f_` and conflicting type names with `T_`. Events and requests join the port and alternative with an underscore.

Persist the next state and outgoing requests together. Deduplicate inputs and use stable delivery identities. An `emit` represents an intention. Only a trusted receipt can establish external completion. Keep pending work and the policy version that issued it available during upgrades. The generated module performs no storage, network access, sender authentication or retry scheduling. For a journaled case, [append every event through the journal](JOURNAL.md#use-the-generated-code) to preserve receipt identities.
