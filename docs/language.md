# Write a process

A **process** decides what to do when something happens to one case. A refund claim, for example, can be waiting for inspection when a manager tries to approve it. The rule must decide whether to accept the approval, what to remember and whether to request payment.

[Describe the decision first](review.md). Then write the rule and the outcome you expect in a `.vow` file. The compiler checks that they agree.

## A complete process

Read the [refund process](../examples/refunds.vow) from `start` first. The lines above it name the facts the shop can receive (`source`), the work it can request (`sink`) and the stages a claim can reach (`state`). Amounts are in cents, so $50 is `5000`.

After [installation](install.md), run `./vow inspect examples/refunds.vow` to see field types and rules without running the full check.

```text
edition 1
module Shop.Returns version 1
key Claim
type Cents = Int[1..50000]

source Desk = Open(amount: Cents, limit: Cents)
source Inspector = Passed | Failed
source Manager = Approve | Refuse
sink Refunds = Pay(amount: Cents)

process Refund by Claim {
  state Pending(amount: Cents, limit: Cents) | Review(amount: Cents) | Requested | Declined
  start Desk.Open(amount, limit) -> Pending(amount, limit)
  in Pending(amount, limit) {
    on Inspector.Passed when amount < limit -> Requested emit Refunds.Pay(amount)
      else -> Review(amount)
    on Inspector.Failed -> Declined
    expect Inspector.Passed when amount == limit -> Review(amount)
  }
  in Review(amount) {
    on Manager.Approve -> Requested emit Refunds.Pay(amount)
    on Manager.Refuse -> Declined
  }
  otherwise reject OutOfOrder
}
```

### Follow one claim

1. `Desk.Open` starts a claim. Save the amount **and the limit at opening** so a later policy change cannot move the threshold.
2. In `Pending`, a failed inspection ends in `Declined`. A pass below the limit requests payment. Every other pass needs review.
3. In `Review`, only a manager can request payment or decline. After approval, another approval hits the default rejection. `Requested` means the payment instruction exists. The process has no bank receipt to prove that money moved.

## Choosing an outcome

| Construct | What it does |
| --- | --- |
| `start` | Handles the opening event when there is no saved state. |
| `in` and `on` | Match the current state and event, binding the fields you can use. |
| `when` and `else` | Test a condition. The local `else` covers every other value for the same state and event. |
| `->` and `emit` | Return a new state and zero or more requests, in written order. |
| `reject Reason` | Keep the prior state and request nothing. |
| `otherwise reject Reason` | Handle every remaining typed input. This default is required. |
| `expect` | Check the selected answer for every matching input, including a default rejection. |

Use `==`, `!=`, `<`, `<=`, `>` or `>=` where the type permits it. Join comparisons with `and`. At least one operand must be a field. Guards for the same state and event must be disjoint. Source order gives no priority. Each declared event needs an opening rule or handler.

An expectation checks the next state, ordered requests and arguments, or the rejection reason. An impossible guard fails the check. Cover both required and forbidden outcomes. A process that rejects every claim could satisfy a rule that only forbids overpayment.

## What stays the same throughout a case?

A lease keeps its identifier. A meter changes the remaining minutes. A broker can amend the quota. Only the identifier belongs in `fixed`.

```text
process ComputeLease by Lease {
  fixed lease: Lease

  state Running(quota: Minutes, left: Minutes)
      | Finished(quota: Minutes)

  start Broker.Funded(lease, quota) -> Running(quota, left = quota)

  in Running(quota, left) {
    on Meter.Usage(lease as ref, left as balance)
      when ref == lease
      and balance < left
      -> Running(quota, left = balance)

    on Broker.Close -> Finished(quota)
  }
  otherwise reject InvalidReport
}
```

Declare each fixed field before `state`. Bind it by the same name on the opening event. Every state stores it, including final states. Leave it out of state patterns and moves. Write it explicitly in outgoing requests, concrete examples and migration records. A fixed field cannot be overwritten, shadowed or adjusted by a journal. Keep data you need to forget in individual states.

The compiler places fixed fields first, in declaration order. Run `inspect` to see the full record layout. The [complete lease example](../examples/startups/Compute.vow) covers cancellation, corrected readings and refunds.

## Which replies belong here?

The [clinic](../examples/startups/Authorization.vow) checks the request and round before considering the payer's answer. The saved request reference is fixed. The filing round changes.

```text
on Payer.Decision(outcome, record) {
  matching ref, round

  match disposition(outcome, round) {
    Final -> Decided(record, outcome)
    Consult -> Review(record)
      emit Desk.Review(ref, record)
  }
}
```

A grouped `on` owns the whole state and event pair. Read it in order.

1. `matching` binds the listed event fields and compares them with the same named fields in the saved state. Omit them from the event pattern. A mismatch uses the process rejection unless you specify `else -> reject Reason`.
2. `require` checks eligibility and supplies its own refusal. A mismatch takes priority over an eligibility failure.
3. Give one direct answer with `->`, use disjoint `when` branches or match a choice. Every eligible input needs exactly one answer. A single `when` can have a local `else`.

Here is the [signing rule](../examples/startups/Invoice.vow). An independent manager can sign alone only for a known destination below the threshold.

```text
on Manager.Sign(person) {
  require person != maker else -> reject MakerCannotSign

  when routing == Known
  and amount < 5000.00
    -> Ready(destination, amount)

  else -> Second(destination, maker, amount, first = person)
}
```

Use `in Waiting | Escalated` to share the same handlers when both patterns bind the same fields, names and types. Each state is checked independently. The [release gates](../examples/startups/agents/Gate.vow) share one timeout this way.

## When to name a policy

A policy answers a question using only its arguments. The handler decides what to save and which requests to send. Declare the choice types with the other types and place local policies after the ports, before the process.

```text
type Disposition = Final | Consult

policy disposition(outcome: Outcome, round: Round) -> Disposition {
  match outcome {
    Approved -> Final
    Denied -> match round {
      Initial | Supplement -> Consult
      Appeal -> Final
    }
  }
}
```

Each `match` must name every alternative exactly once. Adding a filing round points to the missing answer under `Denied`. Approval already settles the question without consulting the round. If the event field alone determines the action, use `match round` directly in the handler.

Parameters and results must be named choice types. Supply bound fields in parameter order. Each parameter must be used somewhere, at most once on each path. A policy cannot read a clock, issue a request or call another policy. Use ordinary guards for quantities, deadlines and inequalities.

Run `./vow inspect examples/startups/Authorization.vow` to review the answers before building. Read each row from left to right. An approval settles the question for any filing round.

```text
policy disposition(outcome: Outcome, round: Round) -> Disposition
  outcome  | round                 | Disposition
  Approved | any                   | Final
  Denied   | Initial or Supplement | Consult
  Denied   | Appeal                | Final
```

The table shows up to 32 paths. The type checker checks every branch. Run `vow check` to verify the handlers and examples.

## Named examples and event histories

A handler is the rule that responds to an event. An `expect` inside the process checks every matching input. A named `expect` after the process records a concrete sequence for one case. Here the approval is delivered twice. The second delivery must leave the case closed to further payments.

```text
expect RepeatedApproval {
  in Review(amount = 5000)
  Manager.Approve -> Requested emit Refunds.Pay(amount = 5000)
  Manager.Approve -> reject OutOfOrder
}
```

Example names must be unique within the file. Start from a fresh case by omitting `in`, or supply a fully populated state with `in`. Each example starts independently.

Give fictional identities names with `given`. Each name represents a distinct sample of its declared key type. Reusing the name reuses that sample. Inside the example, `ref` means `ref = ref`. You can also name a timestamp with `given due = 9000ms`.

```text
expect ReviewOnlyTheCurrentRound {
  given ref: RequestId
  given revised: Packet
  given oldApproval, denial: DecisionRecord

  in Filed(ref, round = Supplement, packet = revised)

  Payer.Decision(ref, round = Initial, outcome = Approved, record = oldApproval)
    -> reject UnexpectedEvidence

  Payer.Decision(ref, round = Supplement, outcome = Denied, record = denial)
    -> Review(ref, record = denial)
    emit Desk.Review(ref, record = denial)
}
```

- Supply all fields in saved states and expected results. A key like `"file-12"` means that exact ID. Quoted IDs accept ASCII letters, digits, dot, underscore, hyphen and `@`. The older `@A12` spelling means `"@A12"`. Removing the prefix changes the identity. Use either exact IDs or local samples for each key type in an example. Keep real customer data out of examples, diagnostics and generated tests.
- Give every event an answer after `->`. A move states the complete next state and all requested work in order. A rejection names the reason, keeps the state and requests nothing.
- `vow check` replays each named example. Error `V208` identifies the first failing step in each example and shows both answers. `vow build` includes the examples in the generated tests. `vow diff` replays the prior examples against a candidate and reports added, edited or removed examples for review.

For exploration, pass a separate [event history](../examples/refund-events.vow) to `vow run`. Omit the `expect Name` header and braces. Replace local samples with exact values. Answers are optional in a history. Leave one out to see what the current decision would do.

```text
in Pending(amount = 5000, limit = 5000)
Inspector.Passed
Manager.Approve -> Requested emit Refunds.Pay(amount = 5000)
Manager.Approve -> reject OutOfOrder
```

The output shows the prior state, event, result and handler line. `else` points to the handler whose guard failed. `otherwise` means no handler selected an answer. `vow run` keeps the replay in memory and never delivers requests. Add `--explain` to an ordinary event replay to see each tested guard and the source line for the result. Journal histories show their recorded outcomes. Use the same process revision as the saved data.

Try it with the [refund history](../examples/refund-events.vow).

```sh
./vow run examples/refunds.vow examples/refund-events.vow --explain
```

## Types and names

A process file defines one process. A [library](#local-libraries) defines shared declarations without a process. Names start with an ASCII letter and contain only ASCII letters and digits. Capitalize types, ports and alternatives. Start fields and local bindings with lowercase letters. Use `//` for a comment. Whitespace between tokens has no effect on a decision. See the [grammar](../modules/syntax/src/main/antlr4/Vow.g4).

- `edition 1` selects the grammar. Module versions are positive integers. A dotted module name and the process name identify the decision across releases.
- `key Claim` introduces a distinct identity type. The generated Scala constructor accepts nonempty strings. In a `.vow` example use the [key literal syntax](#named-examples-and-event-histories). Keys of the same type support equality and inequality. The host chooses which case an event concerns and supplies its saved state.
- `instant Time` declares a distinct type of Unix timestamps in milliseconds, from `0ms` to `9223372036854775807ms`. Compare two fields of the same instant type with any comparison operator. Use concrete timestamps only in examples and histories. The host supplies all timestamps used by the decision.
- `Int[1..50000]` includes both endpoints. Bounds and literals are nonnegative 32-bit integers. Two named ranges have distinct types even when their bounds coincide. An integer literal takes its type from a field and must lie in range.
- `source` lists the events the host can supply. `sink` lists requests the host can receive. A declaration gives the field names, types and public field order.
- A pattern binds every named field once. `revision as reply` introduces a new local name. In a result, `revision = reply` assigns that value. A bare field uses its own name. Bindings and assignments may be written in any order.

## Named choices

A desk can send notices by email, letter or app. Only app notices can use a short preview. The [delivery library](../examples/notices/Notice/Delivery.v2.vow) defines the available channels and formats.

```text
type Channel = App | Email | Letter
type Format = Brief | Full
```

Declare at least two distinct capitalized names separated by `|`. Each field carries one member of its declared type. In the [notice process](../examples/notices/v2.vow), the guard gets the type of `App` from `channel`. The assignment gets the type of `Brief` from the destination field.

```text
on Desk.Shorten when channel == App -> Pending(channel, format = Brief)
  else -> reject FullTextRequired
```

Use `==` or `!=` to compare choices. Two types may both have a member called `Full`. You cannot copy a field of one type into a field of the other. The compiler rejects unknown members with `V116` and lists the valid names. Numeric positions and ordering comparisons have no meaning for choices.

The checker considers every member, including those absent from the guards. A local `else` or the process default handles the remaining cases. Adding a member can therefore change which inputs reach a rejection. Write an `expect` for any outcome you need to guarantee.

## Calculations and structured values

The [packing process](../examples/packing/v2.vow) sets the work route from the unit count. A worker can record a fee up to ten cents. A reading of nine cents incurs a one-cent charge. A reading of ten cents must take the rejection branch.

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

Both branches must have the destination type. The condition uses one ordinary comparison. Use `+` or `-` for integers and decimals. Integer fields also support `*`. Both operands must have the destination type and each literal must fit its range. Nested calculations, arithmetic inside guards, division and decimal multiplication are outside this edition. Examples and histories supply concrete values.

`V211` identifies an out-of-range result and shows the input and calculation in minor units. The verifier covers the full range of each arithmetic operand. [Z3](decision-checks.md#symbolic-checks) checks both small and large ranges. An unresolved check reports `V202`. Even experimental builds require arithmetic safety.

## Local libraries

The [returns process](../examples/store/return.vow) starts with these imports.

```text
edition 1
module Store.Returns version 1

import Store.Types version 1 { Receipt, Branch, Cents as Price }
import Store.Counter version 1 { Counter as Desk }
import Store.Books version 1 { Ledger }
```

The compiler looks for [`Store/Types.v1.vow`](../examples/store/Store/Types.v1.vow) next to the process file. Each dot starts a directory or file name. The last name takes the suffix `.v1.vow`. The module and version inside the file must match.

```text
edition 1
module Store.Types version 1

key Receipt
key Branch
type Cents = Int[1..1000000]
```

A library may import another library. All paths start at the directory containing the process, including imports inside a library. The compiler stays within this directory and reads local files only. Each build can use one version of each module. Cycles fail with the import path in the diagnostic.

Put imports after the header and before declarations. Name each module once per file and list each selection once. A library exports the types, sources and sinks it declares. Imported names stay private to that file. Library declarations share one namespace. Use `as` to avoid a name collision.

For example, [`Store.Counter`](../examples/store/Store/Counter.v1.vow) imports `Branch` and `Cents` to describe `Counter.Open`. Selecting `Counter as Desk` brings in every event and its field types. To declare a state using those types, select them directly from `Store.Types`. The compiler knows that `Desk.Open` supplies the exact type that the state calls `Price`. Another library's `Cents` would be a different type, even with identical bounds.

### Reviewing changes

Inspect the resolved types, ports and hashes. After reviewing the library changes, refresh the lock and check the process.

```sh
./vow inspect examples/store/return.vow
./vow lock examples/store/return.vow
./vow check examples/store/return.vow
```

Commit `return.vow.lock` with the sources. The lock pins every direct and indirect dependency. A process without imports needs no lock.

If the lock is missing or stale, inspection prints `UNLOCKED`. Commands that verify the process stop with `V126`, including experimental builds. Locking checks names and types. Run `vow check` afterwards to verify behavior. Each process has its own lock, so accepting changes for one leaves the others untouched.

Keep released library files available for old processes. To introduce version 2 of `Store.Types`, add `Store/Types.v2.vow` with a matching header. Update the imports in every dependent library on the new process's import path. Give those libraries new versions too if old processes still use them. Compare the old and new processes with `vow diff`.

## When the next event is not enough

Suppose a failed job can be retried, but an expired job cannot. Both histories end in `Failed(ticket)`. When `Desk.Retry` arrives, the handler sees the same state and event in both cases. No guard can tell them apart.

Write both histories as named examples. If they require different states, requests or rejection reasons for the same inputs, `V214` points to the conflicting steps. Sample names are local, so renaming a ticket in one example does not distinguish the histories. Different exact IDs remain distinct.

Save the reason for failure, split the states, or supply the missing fact with the event. If the requirements disagree, correct the examples. This check compares the steps you wrote. It cannot infer an unwritten requirement.

Use a [commitment](commitments.md) to keep track of an unpaid amount across several events. Use a [flow](flows.md) when another process must answer a request. To call a single decision from your application, see [generated Scala](scala.md).
