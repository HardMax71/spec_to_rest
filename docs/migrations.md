# Change a process safely

Changing a rule can affect cases already in progress. First [decide which outcomes should change](changes.md). Then compare the versions before converting any records.

| Question | Command |
| --- | --- |
| Can an old case get a different answer? | `diff OLD NEW` |
| Can I translate old records without changing any old decision? | `diff OLD NEW --migration MAP` |
| How do I convert records in my application? | `emit-migration OLD NEW MAP` |
| Did the wiring between processes change? | [Compare flows or upgrade a case file](workers.md#change-the-participants-in-a-live-case) |

## Review a policy change

A booking desk used to approve requests for one or two places. The new policy permits only one. Compare [yesterday's policy](../examples/freight/v1.vow) with [today's](../examples/freight/v2.vow).

```sh
./vow diff examples/freight/v1.vow examples/freight/v2.vow
```

The report includes a concrete case and, when available, a short history that reached it.

```text
REVIEW  Freight.Desk v1 -> v2

These examples show where the decision changed.

How to reach this state in the previous version
  1. Desk.Open(places=2, cents=1)

  State     Review(places=2, cents=1, revision=1)
  Event     Desk.Approve(revision=1)

  Before    Move to Waiting(places=2, cents=1, revision=1) and request Booking.Reserve(places=2, revision=1)
  After     Reject with NotApplicable

Review the changes to expectations with the policy owner.
  Added Review / Desk.Approve (new version, line 33)

Checked 15 representative inputs including unfinished work.
```

`REVIEW` exits successfully. Decide whether the new policy should apply to bookings already awaiting approval. Old expectations still apply even if the new file removes them. For example, the desk still has to honor an earlier reservation when a matching reply arrives after a timeout. The expectation in `Checking` protects that case.

## Migrations

A **migration** translates saved states, incoming events and pending requests into the new format. The compiler checks the translation before generating a converter. Your application applies it to the records.

A library adds renewals. Existing loans have no renewal count. A reader may already have sent a return, and staff may be waiting for a restocking request. The [loan migration](../examples/loans/upgrade.vow) covers all three.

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
- Give distinct old alternatives distinct destinations. You can initialize additional fields with a conditional or a calculation. The [packing migration](../examples/packing/upgrade.vow) derives the new route from the old unit count. Calculations must fit for every possible old record. The original fields must still be copied intact. A migration cannot perform external lookups or combine multiple cases.

### Separate record changes from policy changes

A migration fails if **any** decision on the old inputs changes, including a decision without an `expect` rule. Ordinary `diff` allows policy changes outside protected commitments, expectations and examples when schemas match. To review a policy change separately, first migrate the records with equivalent rules, then compare the policy revision using ordinary `diff`. [How the check works](preservation.md#checking-a-migration)

## What happens on new inputs?

An upgrade can preserve every old answer and still give a surprising answer to a new question. Suppose the clinic adds a `Correction` round. The old condition `round != Appeal` now sends a denied correction back to review. A closed `match round` instead requires the author to choose an answer.

After checking the old version, `diff --migration` reports new choices, states and events separately. `REVIEW` means you can still generate the converter. Look at the rule and its result, then follow the shortest setup the checker found. A saved state without a known path may be hypothetical.

- **Explicit answer** means the selected path tested that choice by equality or inspected it in a policy match. When two fields share a type, check which field the rule inspected. Comparing a reply with the saved value checks that they agree. It does not choose an answer for that value.
- **No explicit case** means a broader rule or fallback answered this example. Check that the default is intentional.
- **Changed ranges and derived fields** are listed for review. The examples focus on added alternatives and constructors on checked routes. Up to 12 representative decisions are shown. The compiler cannot infer the requirement for a new value.

If the same round can occur twice, matching the case and round may accept an old reply. Have the other party return a distinct filing identifier. Add an example that delivers the earlier reply after the second filing.

A fixed field still appears in the saved record. Copy a retained fixed field directly into the new state. Removing the declaration prompts review.

## Upgrade cases already in progress

Run the comparison before generating a converter.

```sh
loans=examples/loans
./vow diff "$loans/v1.vow" "$loans/v2.vow" --migration "$loans/upgrade.vow"
./vow build "$loans/v2.vow"
./vow emit-migration "$loans/v1.vow" "$loans/v2.vow" "$loans/upgrade.vow"
```

`REVIEW` here means the old decisions survive the migration, but the application now needs to deliver `Inventory.Restock` in place of `Shelf.Store`. The expectation declarations also changed. Try changing just the migration to `renewals = 1`. The two programs still pass individually, but opening a loan now gives different results depending on when the upgrade happens. The compiler shows both outcomes and refuses to write the converter.

### Test the converter

Use the [Scala Native build tools](scala.md#run-a-test-application). Compile the checks with both the new decision and the converter.

```sh
scala-cli --power package --native --native-version 0.5.10 \
  --scala 3.6.3 -deprecation -feature -Wunused:all -Werror --server=false --jvm system \
  out/LoanDecision.scala out/LoanMigrationV1ToV2.scala \
  out/LoanMigrationV1ToV2Checks.scala -o out/check-loans
./out/check-loans
```

```text
OK Library.Loans.Loan v1 -> v2 | 30 migration tests passed
```

The tests check the translated records directly, including requests already waiting for delivery. They also feed translated inputs to the compiled decision and compare the results with the old rules.

For the application, compile `LoanDecision.scala` and `LoanMigrationV1ToV2.scala` together. [LoanDemo](../examples/loans/LoanDemo.scala) shows how to translate stored values and process a return. Your application controls when records are read, converted and saved. [Migration rules and limits](#migrations)

### Using a converter

The converter includes `Previous` constructors for the old data, so you can decode a saved loan without linking the old decision. For a journal, `Previous` also includes the old decision to replay accepted inputs.

```scala
import vow.generated.Library.Loans.LoanMigrationV1ToV2 as Upgrade

val active =
  for
    book <- Upgrade.Previous.BookId("B12")
    days <- Upgrade.Previous.Days(14)
    loan <- Upgrade.state(Upgrade.Previous.State.Borrowed(book, days))
  yield loan
```

Use `key`, `state`, `event` and `request` to convert values. There is no `request` method if the old process has no sinks. Each returns an `Option`. Stop on `None` and keep the original record. In particular, never pass a failed state conversion to `decide` as a fresh case.

Check the stored version against `fromVersion` before decoding. The converter checks the target decision's version, verification label and source hash. Build both files together from the same revision. A comment or line ending change also produces a new hash.

The converter performs no I/O. The host must preserve case identity, pending request IDs, order and delivery status, and commit the converted data and version together. Translating an old request does not authorize sending it again.

## Preserving a commitment

Keep its name, protected fields in declaration order, issue event and receipt event stable. The [credit migration](../examples/credits/upgrade.vow) maps an old pending state to a renamed one. Its new fields must still carry the original terms. A change that silently removes a duty, creates one on existing records or substitutes a different receipt produces an `ERROR` naming the failed commitment and blocks converter generation. The compiler checks these conditions even when every handler produces the same output as before.

For a deadline, preserve the boundary, clock event and reading, trusted receipt field and recorded outcomes. The [delivery upgrade](../examples/deliveries/upgrade.vow) renames the overdue state and reorders its fields. Swapping the signature and observation times would change the business meaning even though both have type `Time`. The compiler rejects that mapping.

The [order upgrade](../examples/orders/upgrade.vow) renames the state awaiting credit and reorders its fields. It must preserve the order, original total and current balance separately. The comparison also protects the progress source, cancellation eligibility and authority, compensation name and evidence, and which states record each outcome.

A journal upgrade must preserve its commitment, ID type, source names and identities, and authority for each operation. Keep every event on its original source. Map each adjustable quantity exactly once in pending states. A second copy could fall out of date after a correction. The compiler blocks dropping a journal or adding one to an existing duty with no receipt history. See [how to upgrade a live case](journal.md#upgrade-a-live-case).

## Adding a choice

[Version 1](../examples/notices/v1.vow) supports `Email` and `Letter`. [Version 2](../examples/notices/v2.vow) adds `App` and records a format. The [migration](../examples/notices/upgrade.vow) preserves the channel and supplies `Full` for both saved states and queued requests.

```text
state Pending(channel) -> Pending(channel, format = Full)
sink Outbox.Send(channel) -> Outbox.Send(channel, format = Full)
```

Preserve decimal scale when widening a range. Optional choices and sequences can gain members, and sequence bounds can increase. Changing an optional choice into a sequence changes the type.

Reordering members preserves their meaning. Adding a member changes the public schema and requires a migration for comparison. An empty mapping body suffices when every old record carries over unchanged. Removing or renaming a member in a stored state, event or request fails with `V307`, even if none of the examples used that member.

Try the expanded channel list with `./vow run examples/notices/v2.vow`. To check the old queued requests too, run the following comparison.

```sh
./vow diff examples/notices/v1.vow examples/notices/v2.vow \
  --migration examples/notices/upgrade.vow
```

Look for two different answers about `App`. The `Desk.Shorten` rule names `App` and allows a brief notice. The `Desk.Confirm` rule checks only that the requested and saved channels agree. It accepts a matching pair for any channel, including `App`. If a future channel needs a separate confirmation step, use an exhaustive [match](language.md#when-to-name-a-policy) so the next addition requires a decision.
