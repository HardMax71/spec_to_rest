# Write a process

A process answers one question at a time. Given the saved state of one case and an incoming event, should the application accept it? If so, what should it save and what work should it request?

## A complete process

Here is the whole [refund process](../examples/refunds.vow) from the [first walkthrough](../README.md). Run `./vow inspect examples/refunds.vow` to see its types and handlers without running the full check.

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

Read it from the desk's point of view.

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

## Named examples and event histories

A handler's `expect` states a rule for every matching input. A named `expect` after the process records a concrete sequence for one case. Here the approval is delivered twice. The second delivery must leave the case closed to further payments.

```text
expect RepeatedApproval {
  in Review(amount = 5000)
  Manager.Approve -> Requested emit Refunds.Pay(amount = 5000)
  Manager.Approve -> reject OutOfOrder
}
```

Example names must be unique within the file. Start from a fresh case by omitting `in`, or supply a fully populated state with `in`. Each example starts independently.

- Supply every field by name. Use a named choice such as `Letter`, an integer within its declared range, a timestamp such as `1700000000000ms` or a symbolic key such as `@A12`. Keys contain one or more ASCII letters or digits after `@`. Reusing the same key of a given type refers to the same identity within the example. Choose fictional values since the compiler prints them in diagnostics and embeds them in generated tests.
- Give every event an answer after `->`. A move states the complete next state and all requested work in order. A rejection names the reason, keeps the state and requests nothing.
- `vow check` replays each named example. Error `V208` identifies the first failing step in each example and shows both answers. `vow build` includes the examples in the generated tests. `vow diff` replays the prior examples against a candidate and reports added, edited or removed examples for review.

For exploration, pass a separate [event history](../examples/refund-events.vow) to `vow run`. Use the same body without the `expect Name` header and braces. Answers are optional in a history. Leave one out to see what the current decision would do.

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

Write one process per `.vow` file. Names start with an ASCII letter and contain only ASCII letters and digits. Capitalize types, ports and alternatives. Start fields and local bindings with lowercase letters. Use `//` for a comment. Whitespace between tokens has no effect on a decision. See the [grammar](../modules/syntax/src/main/antlr4/Vow.g4).

- `edition 1` selects the grammar. Module versions are positive integers. A dotted module name and the process name identify the decision across releases.
- `key Claim` introduces a distinct identity type. Its constructor accepts nonempty strings. Keys of the same type support equality and inequality. The host chooses which case an event concerns and supplies its saved state.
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

`V211` identifies an out-of-range result and shows the input and calculation in minor units. The verifier tries every value of a type used in arithmetic. Keep these ranges small. An unresolved check reports `V202`. Even experimental builds require arithmetic safety.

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

Use a [commitment](commitments.md) to keep track of an unpaid amount across several events. Use a [flow](flows.md) when another process must answer a request. To call a single decision from your application, see [generated Scala](scala.md).
