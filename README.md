# Vowfox

When a policy changes, what happens to cases already in progress? Describe the states, events and expected outcomes of a business process. The compiler checks the rules and shows concrete cases where two versions disagree.

Use `.vow` for every source file. Start a file with a versioned module, a flow, a migration or a sequence of events. The compiler reads the declarations to tell them apart. Each file has one role. A module can define a process or share types and ports. Use `vow check` to test its rules, `vow diff` to compare versions and `vow build` to generate a Scala 3 module with matching tests.

**Edition 1 is a working preview.** The compiler checks individual decisions and explores connected processes. You can run a case locally or [embed a whole flow](FLOWS.md#embed-a-flow-in-your-application). Your application owns storage, scheduling and delivery. [What the checks cover](VERIFICATION.md)

## Install the compiler

Use a native bundle for your operating system and processor. The release workflow targets `linux-x86_64`, `linux-arm64`, `darwin-x86_64` and `darwin-arm64`. Choose a [release](https://github.com/HardMax71/vowfox/releases) that contains both the archive and its checksum. If there is no bundle for the version you need, [build from source](CONTRIBUTING.md).

For example, with the Linux x86-64 files in the current directory, verify the download before unpacking it.

```sh
sha256sum -c vow-linux-x86_64.tar.gz.sha256 &&
  mkdir vow-bundle &&
  tar -xzf vow-linux-x86_64.tar.gz -C vow-bundle &&
  cd vow-bundle &&
  ./vow --help
```

To install it for your account, run `mkdir -p "$HOME/.local/bin"` and `install -m 755 ./vow "$HOME/.local/bin/vow"`. Keep the extracted directory for the examples and proofs.

### What needs to be installed?

The compiler and verifier are written in Scala. The native `vow` executable runs on its own. You can check, compare and build processes without installing Java, Scala or Node.js.

| What you want to do | What you need |
| --- | --- |
| Compile the generated Scala into a native application | [Scala CLI, a JDK and Clang](#run-a-test-application) on the build machine. The resulting executable runs without a JVM or Node.js. |
| Get diagnostics and completions while editing | [The optional language server](editor/README.md) uses Node.js and npm for editor protocol support. It sends unsaved text to your local `vow` executable. |
| Try the [HTTP worker example](FLOWS.md#run-workers-on-separate-machines) | Node.js and `vow`. The example uses built-in Node.js libraries. You can integrate the generated Scala directly into your application without this worker. |

## Try a policy change

A carrier confirms a two-place reservation a day late. This morning the desk began approving only one place at a time. Does yesterday's customer still get the agreed price?

Run the following in the extracted directory. From a source checkout, [build the compiler](CONTRIBUTING.md) and substitute `./target/vow` for `./vow`.

```sh
./vow inspect examples/freight/v2.vow
./vow check examples/freight/v2.vow
./vow diff examples/freight/v1.vow examples/freight/v2.vow
./vow build examples/freight/v2.vow --out out
```

`inspect` shows field types, the events each state handles and the source lines to review. It resolves names and types without running the full verification. In this example, `Booking.Reserve` asks the carrier for a reservation. Only `Carrier.Accepted` confirms it. A decline leaves no places on hold. `check` then checks the rules and expectations.

[Version 1](examples/freight/v1.vow) lets a clerk approve two places. [Version 2](examples/freight/v2.vow) changes one guard. The comparison supplies an example a developer can replay.

```text
CHANGE | Review(places=2, cents=1, revision=1) / Desk.Approve(revision=1)
  Prior history: Desk.Open(places=2, cents=1)
  Before: Waiting(places=2, cents=1, revision=1) emit Booking.Reserve(places=2, revision=1)
  After:  reject NotApplicable
```

The old reservation still needs an answer. In the `Checking` state, an expectation fixes what happens after a timeout.

```text
expect Carrier.Accepted(revision as reply) when reply == revision
  -> Sent(cents) emit Customer.Quote(cents, revision)
```

Try adding `and places == 1` to the matching `on Carrier.Accepted` guard in that state. Leave `expect` unchanged. Checking now fails with `V204` and a two-place counterexample. An expectation checks the decision independently. It never handles a message itself.

## Replay a case

A drawing was revised after a supervisor approved it. Does that approval still release work? Run the [manufacturing examples](examples/manufacturing.vow) to see each decision and the line that selected it.

```sh
./vow run examples/manufacturing.vow
```

The `RevisedDrawing` example tries a stale revision and the wrong drawing before sending a matching approval. Both refusals leave the same work pending. The third approval produces one request.

```text
5. Awaiting(drawing=@A12, revision=3) / Supervisor.Release(drawing=@A12, revision=3) -> Queued emit Machine.Queue(drawing=@A12, revision=3) | on line 18
```

You can also try a sequence without changing the process. This [refund history](examples/refund-events.vow) starts from a saved case, requests a payment and then repeats the approval.

```sh
./vow run examples/refunds.vow examples/refund-events.vow
```

`run` simulates decisions in memory. It never sends requests. To protect a case on every build, save it as a [named example](LANGUAGE.md#named-examples-and-event-histories) after the process. A change to a previous example's outcome fails `diff` even if someone deletes the example.

## Follow a commitment across an upgrade

A credit goes to the bank. The payment is late, so support takes over. A receipt arrives for the right amount but the wrong account. Does the system still owe the customer?

The [credit process](examples/credits/v2.vow) declares the rule independently of the handlers.

```text
commitment Reimburse {
  issue on Desk.Approve
  keep account, amount
  pending Due | Escalated
  settle on Bank.Paid
}
```

```sh
./vow run examples/credits/v2.vow
./vow diff examples/credits/v1.vow examples/credits/v2.vow \
  --migration examples/credits/upgrade.vow
```

Watch `pending Reimburse(account=@A, amount=1200)` survive the escalation and the wrong receipt. The matching receipt clears it. The [upgrade](examples/credits/upgrade.vow) renames `Review` to `Escalated` and reorders the fields. The compiler checks that the same account is still owed the same amount.

Try changing the `on Clock.Overdue` action and its matching expectation to close the case with `-> Paid`. The [commitment](LANGUAGE.md#commitments) still catches the missing payment evidence.

## Was the delivery late?

A courier delivers a parcel exactly at the cutoff. The signed receipt reaches the desk four milliseconds later, after support has already been alerted. Should the record show a late delivery?

```sh
./vow run examples/deliveries/v2.vow
```

The [delivery policy](examples/deliveries/v2.vow) counts the cutoff as on time and trusts the courier's `occurred` timestamp. The first example ends in `Delivered`. The second ends in `DeliveredLate` even though no timer fired. Try using `observed` in place of `occurred` in all four `when` guards. The checker shows where that decision conflicts with the contract. [How deadlines work](LANGUAGE.md#time-and-evidence)

## What remains after a cancellation?

A customer orders 12 units and receives four. The shop asks the depot to stop. Three more units ship before the depot confirms. How much should the customer get back?

```sh
./vow run examples/orders/v2.vow
./vow diff examples/orders/v1.vow examples/orders/v2.vow \
  --migration examples/orders/upgrade.vow
```

In [the order process](examples/orders/v2.vow), the depot reports the quantity left to ship. Watch `Ship` fall from 12 to 8 to 5. The old confirmation for 8 fails. Confirmation for 5 replaces `Ship` with `Restore`, and only a matching ledger receipt clears it. The second example shows what happens when the final shipment beats cancellation. [How partial fulfillment works](LANGUAGE.md#partial-fulfillment-and-cancellation)

## Coordinate payment and stock

Can a sale finish if stock is reserved before payment arrives? Check both orders of arrival in the [checkout flow](examples/checkout/shop.vow).

```sh
./vow explore examples/checkout/shop.vow
```

[Run a case across restarts](FLOWS.md) to submit events, inspect queued work and acknowledge delivery.

## Keep related obligations separate

A deposit and a balance can both be due on one order. [Name the two payments](examples/checkout/instalments.vow), then [check what happens when two orders compete for the same terminals](FLOWS.md#keep-a-rule-with-the-flow).

```sh
./vow check examples/checkout/instalments.vow
```

## Correct a receipt

A press reports four copies printed, then three more. The desk reduces the order from twelve to ten. The first count turns out to be two, and the press withdraws the second report. How many copies are still due?

```sh
./vow run examples/printing/v2.vow examples/printing/recount.vow
```

Eight copies remain. The [journal](JOURNAL.md) records each accepted report under its own ID, so a recount can change one report while preserving the original evidence. Run the same command without the trace file to try stale updates, retries and a reversal after the job closes.

A correction can also change what happens downstream. [Follow the warehouse example](FLOWS.md#connect-a-receipt-journal) from a corrected count to a stock credit.

## Share definitions across processes

A [sale](examples/store/sale.vow) and a [return](examples/store/return.vow) use the same receipt, branch and amount types. The [counter](examples/store/Store/Counter.v1.vow) accepts events for both processes. Each process decides which request to send to the [ledger](examples/store/Store/Books.v1.vow).

```sh
./vow inspect examples/store/return.vow
./vow run examples/store/sale.vow
./vow run examples/store/return.vow
```

Look for `Price = Store.Types.Cents` in the inspection output. The returns desk calls the amount `Price`. The bound still comes from [one declaration](examples/store/Store/Types.v1.vow).

Both processes include a lock file. If you edit the shared declaration, inspect each affected process and review the change. Use `./vow lock examples/store/return.vow` to accept the change for returns. Sales stays on hold until you update its lock too. See [local libraries](LANGUAGE.md#local-libraries) for the versioning rules.

## Add a delivery channel

The desk adds app delivery to email and letters. The [new rules](examples/notices/v2.vow) allow a short preview in the app. What happens to letters already waiting in the outbox?

```sh
./vow run examples/notices/v2.vow
./vow diff examples/notices/v1.vow examples/notices/v2.vow \
  --migration examples/notices/upgrade.vow
```

The [migration](examples/notices/upgrade.vow) keeps each delivery channel and gives old work the full format. The compiler checks the old inputs and flags the new example for review. See [named choices](LANGUAGE.md#named-choices) for how to declare a set of allowed values.

## Upgrade cases already in progress

The library adds renewals. Yesterday's loans still have a book and a loan period. What should the renewal count be? A return might already be waiting in a queue, or the library might have accepted it and asked staff to put the book back.

The [migration](examples/loans/upgrade.vow) sets the count to zero and translates both kinds of pending work. Check it against [the old rules](examples/loans/v1.vow) and [the new ones](examples/loans/v2.vow).

```sh
loans=examples/loans
./vow diff "$loans/v1.vow" "$loans/v2.vow" --migration "$loans/upgrade.vow"
./vow build "$loans/v2.vow"
./vow emit-migration "$loans/v1.vow" "$loans/v2.vow" "$loans/upgrade.vow"
```

`PRESERVED` means an old event still produces the same decision after translating the records. Try changing just the migration to `renewals = 1`. The two programs still pass individually, but opening a loan now gives different results depending on when the upgrade happens. The compiler shows both outcomes and refuses to write the converter.

Each generation command writes its tests alongside the code. To check the compiled converter, build the migration tests with the converter and the new decision.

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

For the application, compile `LoanDecision.scala` and `LoanMigrationV1ToV2.scala` together. [LoanDemo](examples/loans/LoanDemo.scala) shows how to translate stored values and process a return. Your application controls when records are read, converted and saved. [Migration rules and limits](LANGUAGE.md#migrations)

## Run a test application

The examples below pair a process with a small Scala caller. The compiler generates the decision module. Your application supplies the entry point, storage and integrations.

For several processes acting together, run `./vow inspect examples/studio/batch.vow --requirements` and `./vow build examples/studio/batch.vow --out out`. Inspecting a flow checks its participants and links. Building a flow checks completion across all admitted inputs and any finite number of cases. The resulting module handles linked events for one case and reports its resource use. A second file contains [checks for your host](FLOWS.md#test-a-host). You can use rows, documents or streams as long as the commit protects the same business rules.

For a single process, `./vow inspect examples/deliveries/v2.vow --requirements` lists the evidence, clock readings and external requests the host handles. Process comparisons flag changes to those responsibilities for review. A successful conversion of business records alone cannot validate a deployment.

| Process | Test application | What it checks |
| --- | --- | --- |
| [Library](examples/loans/v2.vow) | [LoanDemo](examples/loans/LoanDemo.scala) | A return in the old format still restocks the right copy. |
| [Manufacturing](examples/manufacturing.vow) | [OrderDemo](examples/OrderDemo.scala) | A release must identify the approved drawing. |
| [Printing](examples/printing/v2.vow) | [PrintDemo](examples/printing/PrintDemo.scala) | A recount after an upgrade still identifies the original receipt. |
| [Freight](examples/freight/v2.vow) | [QuoteDemo](examples/freight/QuoteDemo.scala) | A late reply must match the pending revision. |
| [Returns](examples/refunds.vow) | [RefundDemo](examples/RefundDemo.scala) | A refund exactly at the limit goes to review. |

Compile the generated module and its caller together. For the freight example, the build wrote `out/QuoteDecision.scala`. The build machine needs Scala CLI, a JDK and [Clang for Scala Native](https://scala-native.org/en/stable/user/setup.html). The executable runs without a JVM.

```sh
scala-cli --power package --native --native-version 0.5.10 \
  --scala 3.6.3 -deprecation -feature -Wunused:all -Werror --server=false --jvm system \
  out/QuoteDecision.scala examples/freight/QuoteDemo.scala -o out/test-app
./out/test-app
```

```text
Commit(Sent(12500),List(Customer_Quote(12500,1)))
```

The caller supplies yesterday's pending reservation, observes a timeout, rejects a stale reply and handles the matching confirmation. The result asks the host to send the original 12,500-cent quote. No customer has been contacted.

The standalone `vow` executable needs no JVM, Scala toolchain or external solver. Generated code uses only the Scala standard library. Keep generated files in a dedicated output directory. Successful builds replace the module and its matching test file. Failed checks leave earlier files in place.

## Check the compiled decision

The [returns rule](examples/refunds.vow) sends a refund to review when the amount equals the limit. Would the compiled code still do that if a comparison changed from `<` to `<=`?

A checked build writes `RefundDecisionChecks.scala` alongside `RefundDecision.scala` using expected results from the reference evaluator. Compile it alongside the decision you want to test. No hand-written caller is required.

```sh
./vow build examples/refunds.vow
scala-cli --power package --native --native-version 0.5.10 \
  --scala 3.6.3 -deprecation -feature -Wunused:all -Werror --server=false --jvm system \
  out/RefundDecision.scala out/RefundDecisionChecks.scala -o out/check-refunds
./out/check-refunds
```

```text
OK Shop.Returns.Refund v1 | 34 decision tests passed
```

The test executable stops at the first discrepancy and shows the previous state, incoming event, expected decision and actual decision. Keep the tests separate from the production application. [What these tests cover](VERIFICATION.md#checking-generated-code)

To check that the generated Scala decision matches the process handlers, add [`--proof`](VERIFICATION.md#check-the-emitted-decision) to `build` and run the resulting theory with Isabelle on the build machine.

## Next steps

- [Read the language and command reference](LANGUAGE.md).
- [Review a refund at the approval threshold](examples/refunds.vow) or [a revised manufacturing drawing](examples/manufacturing.vow).
- [Check whether every waiting job eventually finishes](FLOWS.md#check-a-property-over-time) and [reserve work across processes](FLOWS.md#reserve-a-delivery-attempt).
- [Check all order IDs](FLOWS.md#check-every-admitted-input) or [check completion for any finite number of cases](FLOWS.md#check-every-finite-batch-size).
- [Coordinate two jobs on a shared press](FLOWS.md#share-one-resource) or [compare two versions of a flow](FLOWS.md#change-the-participants-in-a-live-case).
- [Follow a calculation](examples/packing/v2.vow) with `./vow run examples/packing/v2.vow --explain` to see why a fee passes one guard and fails another.
- [Inspect the verification method and its limits](VERIFICATION.md).
- [Build from source and run the test suite](CONTRIBUTING.md).

This edition retires the former `.spec` frontend and its REST generators. Prior releases remain in Git history. There is no automatic conversion from a partial service contract to a complete decision.
