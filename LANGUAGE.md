# Edition 1

A file declares a versioned module and one process. Capitalized names identify types, ports and alternatives. Lowercase names identify fields and their local bindings. Names contain ASCII letters and digits, beginning with a letter. Use `//` for a comment. Whitespace has no semantic role. See the [complete grammar](modules/syntax/src/main/antlr4/Vow.g4).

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
- `key Claim` introduces a distinct identity type. The JVM boundary accepts nonempty strings. Keys of the same type support equality and inequality. The host chooses which case an event concerns and supplies its saved state.
- `Int[1..50000]` includes both endpoints. Bounds and literals are nonnegative 32-bit integers. Two named ranges have distinct types even when their bounds coincide. An integer literal takes its type from a field and must lie in range.
- `source` lists the events the host can supply. `sink` lists requests the host can receive. A declaration gives the field names, types and public field order.
- A pattern binds every named field once. `revision as reply` introduces a new local name. In a result, `revision = reply` assigns that value. A bare field uses its own name. Bindings and assignments may be written in any order.

## Choosing an outcome

`start` applies to a case with no saved state. An `in` block selects an existing state. Each `on` handler selects one event. Use `when` with `==`, `!=`, `<`, `<=`, `>` or `>=`. Join comparisons with `and`. At least one operand must be a field. All guards on a state and event must be disjoint. Source order gives no priority.

A matching move returns the next state and zero or more `emit` requests in written order. `reject Reason` preserves the previous state and requests nothing. A local `else` covers the complement of the guard on that event. A required `otherwise reject Reason` handles every remaining decoded input. Each declared event must appear in a real handler or the opening rule.

An `expect` clause uses the same patterns and guard syntax. For **every** matching combination of fields, the selected outcome must match its state, requests in order, and rejection reason. An impossible guard is an error. Add expectations for both required work and forbidden work. A check cannot discover a business requirement that nobody supplied.

## Running the compiler

| Command | Behavior |
| --- | --- |
| `vow check file.vow` | Parse, resolve types, check handlers and verify expectations. |
| `vow diff old.vow new.vow` | Check both programs, compare schemas and show representative changes for compatible states. Argument order determines the direction. |
| `vow build file.vow [-o directory]` | Write one Scala 3 source file in `out` or the given directory. The long option is `--out`. |
| `vow build file.vow --experimental` | Generate a separately named experimental module. An analysis budget may remain unresolved if handler selection is unambiguous. Syntax errors, type errors and detected violations still fail. |

Every command accepts `--budget N`, a positive bound on the number of representative inputs per analysis. The default is 200000. Exhaustion leaves a required check unresolved and blocks production output. Raising the budget increases potential work. The budget counts cases, not seconds.

Exit status 0 means success, including an ordinary policy change. Status 1 reports an invalid program, incompatible schema or broken expectation. Status 2 indicates incorrect command usage. Status 3 means the analysis was inconclusive. Status 4 reports a driver failure such as a missing file. Diagnostics use ASCII, a stable code and a one-based location for source errors.

## JVM boundary

For `module Freight.Desk` and `process Quote`, import `vow.generated.Freight.Desk.QuoteDecision`. Construct typed values using `Types.Places.from(2)` and read them with `Types.Places.read`. Invalid inputs return `None`. Pass `None` for a new case or `Some(savedState)` for an existing case to `decide`. Events and requests use the port and alternative joined by an underscore.

Persist the next state and outgoing requests together. Deduplicate inputs and use stable delivery identities. An `emit` represents an intention. Only a trusted receipt can establish external completion. Keep pending work and the policy version that issued it available during upgrades. The generated module performs no storage, network access, authorization or retry scheduling.
