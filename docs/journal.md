# Correct a receipt without losing the original

A printer reports seven copies of a twelve-copy order in two batches. The operator then corrects the **first** batch to two copies. How many copies are still due?

The answer depends on the original reports. Keep the order size at twelve for this comparison.

| Reports before correction | Corrected counts | Still due |
| --- | --- | --- |
| 4 then 3 | 2 + 3 | 7 |
| 3 then 4 | 2 + 4 | 6 |

Before the correction both jobs showed five copies left. The balance alone cannot tell you which count to replace. A **journal** keeps each accepted input, the resulting state and its requests. An adjustment adds a new entry that identifies the old one.

## Replay a recount

Run this in the unpacked bundle. If you [built from source](CONTRIBUTING.md#choose-a-build), use `./target/vow`.

```sh
./vow run examples/printing/v2.vow examples/printing/recount.vow
```

In [this replay](../examples/printing/recount.vow), the printer reports four copies, then three. The customer cuts the order to ten before the correction. Finally, the printer withdraws its second report. The report columns show how many copies each report currently counts toward the order.

| Revision | Accepted input | First report | Second report | Ordered | Left |
| ---: | --- | ---: | ---: | ---: | ---: |
| 1 | Open the job | 0 | 0 | 12 | 12 |
| 2 | Report 8 left | 4 | 0 | 12 | 8 |
| 3 | Report 5 left | 4 | 3 | 12 | 5 |
| 4 | Reduce the order to 10 | 4 | 3 | 10 | 3 |
| 5 | Correct the first count to 2 | 2 | 3 | 10 | 5 |
| 6 | Withdraw the second count | 2 | 0 | 10 | 8 |

**A progress report gives the balance left. A correction gives the replacement quantity for one report.** The first report took the balance from twelve to eight, so it counted for four. Changing that four to two puts two copies back on the outstanding balance.

Try replacing `left = 8` with `left = 9` in a copy of the trace. Revision 3 still has five left. Compare revisions 5 and 6 to see how the two histories differ.

## Choose who can change the record

The [printing process](../examples/printing/v2.vow) declares `EntryId` as a key and `Produce` as a [partially fulfilled commitment](commitments.md#partial-fulfillment-and-cancellation). Its journal gives the desk control of the order size and the press control of the counts.

```text
journal Produce by EntryId {
  amend by Desk
  correct by Press
  reverse by Press
}
```

Place one journal after the commitments and before any examples. It needs a commitment with `partial`, a key for entry IDs and a declared source for each operation. The quantity range must start at one. Use separate quantity fields for other commitments.

Every post has its own ID and an expected revision. The revision is the number of accepted posts so far for this case. It starts at zero. In this example `@recount` identifies the correction, and `@first` identifies the progress report it changes.

```text
@recount at 4 correct @first by Press to 2
```

Choose the operation by what changed.

- **Amend** the total when the customer changes the order. Keep all existing credits.
- **Correct** a single credit when the reported quantity was wrong.
- **Reverse** a credit to set it to zero and retire the receipt ID.

All three leave the case in the same pending state, preserve any deadline and produce no requests. None can undo work already performed outside the process.

## Test an adjustment

In a named history, start with an empty journal. Give each post an ID, an expected revision and the full expected answer. For example, append this to a copy of the printing process.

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

For a separate [history file](../examples/printing/recount.vow), use `history { ... }` with no name. Expected answers are optional there. A plain sequence of events cannot restore the credit attached to a receipt.

`V132` identifies an invalid journal or unknown source. `V133` means a revision is outside the nonnegative signed 64-bit range.

## Diagnose a rejected post

Run the named `Recount` history to see the failure cases and the final packing request.

```sh
./vow run examples/printing/v2.vow
```

| Rejection | What to check |
| --- | --- |
| `Duplicate` | This exact input, including its expected revision, was accepted. Look up the saved result. |
| `ConflictingId` | The ID already belongs to a different accepted input. Investigate before retrying. |
| `StaleRevision` | Another post may have won. Reload the case before deciding whether the command still makes sense. |
| `Unauthorized` | The supplied source cannot make this change. |
| `NotPending` | The duty has yet to open or has already closed. |
| `UnknownReceipt` | The target must be an accepted progress report from this case. |
| `ReversedReceipt` | A reversal already retired this receipt. |
| `Unchanged` | The proposed total or credit equals its current value. |
| `InvalidBalance` | The change would leave no positive balance within the total. Closing the duty needs its own evidence. |

An ordinary event can also receive a rejection from a process handler, such as `NotApplicable` for a count on the wrong job. A rejection leaves the revision, state and credits unchanged. Rejected attempts consume no IDs. Store them separately if the business needs an audit of attempts. After settlement or confirmed cancellation, handle a dispute in a separate case linked to the original.

## Use the generated code

```sh
jobs=examples/printing
./vow build "$jobs/v2.vow" -o out
./vow emit-migration "$jobs/v1.vow" "$jobs/v2.vow" "$jobs/upgrade.vow" -o out
```

[PrintDemo.scala](../examples/printing/PrintDemo.scala) restores a version 1 job, upgrades it, corrects the first report and checks the result after another restart. Use the same [Scala Native toolchain](scala.md#run-a-test-application) as the refund demo.

```sh
scala-cli --power package --native --native-version 0.5.10 \
  --scala 3.6.3 -deprecation -feature -Wunused:all -Werror --server=false --jvm system \
  out/PrintRunDecision.scala out/PrintRunMigrationV1ToV2.scala \
  examples/printing/PrintDemo.scala -o out/print-demo
./out/print-demo
```

For each case, start with `Journal.empty`. Submit ordinary events through `Journal.event` and adjustments through `Journal.amend`, `Journal.correct` or `Journal.reverse`. Pass the resulting input to `book.append`. Calling `decide` directly bypasses the journal.

1. Authenticate the sender and choose the case and source at the application boundary. An `Authority.Press` value is only a label.
2. On `Left(reason)`, keep the current book. On `Right(updated)`, save the accepted entry and queue its requests in one transaction, conditional on the stored revision still matching. Use stable IDs for delivery.
3. On restart, call `Journal.restore` with the accepted inputs in order. Retain the source version and the original evidence. Check the replay against stored outcomes before resuming. Never deliver historical requests again during replay.

The generated book keeps the full accepted history in memory. Plan storage and replay costs for long cases. It supplies no database, clock or message delivery service.

## Upgrade a live case

The [migration](../examples/printing/upgrade.vow) renames `Active` to `Printing` and reorders its fields. A state conversion alone would lose the link between the outstanding quantity and `@first`.

Use `Previous.Journal.restore` with the old inputs, then `Upgrade.journal` with the restored book. The converter translates each post, replays it and compares the resulting state and ordered requests with the translated old results. Use `Upgrade.post` for an individual queued input. Stop on failure and keep the original version. Save a successful upgrade together with its version and existing delivery records.

Read [what the verifier establishes](decision-checks.md#checking-corrections) before relying on a history as evidence.

When a corrected receipt can release stock in another process, [connect a journal to a flow](host.md#connect-a-receipt-journal).
