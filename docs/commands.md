# Command reference

Run `./vow --help` for the command list or `./vow post --help` for the arguments to one command. Examples assume the [unpacked bundle](../README.md#install-the-compiler). In a checkout use `./target/vow`.

## Read a result

Start with the first line of `check`, `explore`, `verify` or `diff`. The current source build uses these labels. The v0.1 release uses the earlier wording.

| Result | What to do |
| --- | --- |
| `PASS` | Read the scope. A bound on events gives no deadline for a reply. |
| `REVIEW` | Compare the old and new decisions and check what the application must do differently. |
| `LIMITED` | Follow the suggested command to go beyond the supplied examples or a syntax check. |
| `ERROR` | Start at the reported line. Use the example input or numbered steps to reproduce the failure. |
| `INCONCLUSIVE` | The question is still open. Check the input scope and work limit before retrying. |

In `examples/refunds.vow:18:12`, the last two numbers mean line 18, column 12. The carets mark the relevant text. In a flow with multiple cases, `[2]` identifies the second case. The number before it gives the step in the example.

## Choose the input

Every source file uses `.vow`. Its contents determine what `check` can tell you. Comments can precede the first declaration.

| Source | How to recognize it | What `check` does |
| --- | --- | --- |
| [Process](../examples/refunds.vow) | Versioned module with `process` | Checks handlers, expectations, commitments and named examples. |
| [Library](../examples/store/Store/Types.v1.vow) | Versioned declarations without a process | Resolves names and types. Check each importing process too. |
| [Flow](../examples/checkout/shop.vow) | `edition 1 flow` | Checks completion for all admitted inputs and every finite pool. Checks each declared property at its own case count. |
| [History](../examples/refund-events.vow) | Event, `in` or `history` | Syntax only. Use `run` with the process to check outcomes. |
| [Migration](../examples/loans/upgrade.vow) | `version 1 -> 2` in the header | Syntax only. Use `diff --migration` with both processes. |

## Read and test rules

```sh
./vow inspect examples/refunds.vow
./vow check examples/refunds.vow
./vow run examples/refunds.vow examples/refund-events.vow --explain
```

- `inspect` shows types and bindings. Add `--requirements` to see what the application must supply, store and deliver.
- `run` simulates one history. Omit the history to replay the named examples. `--explain` shows guard results for ordinary events. No worker runs.
- `fmt FILE` prints formatted source without editing the file. `fmt FILE --check` reports a difference. Format before [locking imports](language.md#reviewing-changes) or starting a durable case. Formatting preserves comments and tokens but changes the source hash if the bytes change.
- `lock FILE` pins the reviewed library versions and hashes in `FILE.lock`. Run `check` after locking.

For an unsaved edit, pass `--stdin` to `fmt`, `inspect` or `check`. Keep the original file path in the command so the compiler can find dependencies and locks.

## Compare and generate

| Command | Result |
| --- | --- |
| `diff OLD NEW` | Shows a changed decision or a difference between two flows. Use `--all-inputs` for open flows. |
| `diff OLD NEW --migration MAP` | Checks preservation of old decisions under a [process migration](migrations.md). |
| `build FILE` | Writes a Scala decision or flow and its tests. A failed check leaves earlier output in place. |
| `emit-tests FILE` | Regenerates only the tests. |
| `emit-migration OLD NEW MAP` | Rechecks the mapping and writes a process converter with tests. |
| `emit-migration OLD NEW` | Derives a flow converter. Use `--reconcile` only for a [coordinated capacity change](host.md#change-a-shared-limit). |

Generation defaults to `out/`. Choose another directory with `-o DIR` or `--out DIR`. Use separate directories for different versions.

`build --proof` also writes a [source snapshot and Isabelle checks](code-checks.md#check-the-emitted-decision) for a process, or completion and property certificates for a flow. `build --experimental` can emit a separately named process module without tests when some checks remain unresolved. It still rejects invalid syntax, type errors, ambiguous handlers and detected violations. Keep experimental output out of production.

## Explore a flow

```sh
./vow explore examples/checkout/payments.vow --all-inputs --any-cases
./vow verify examples/checkout/payments.vow 'AF(finished)' --all-inputs
```

`explore` looks for a deadlock or cycle and reports an event bound on success. `verify` asks a [specific question](flows.md#read-the-query) from a fresh configuration. Both take `--cases N` for a fixed population, `--all-inputs` to cover open ports and `--proof` to export a certificate for a complete check. Only `explore` accepts `--any-cases` in place of `--cases N`.

## Work with a local case

These commands take a flow path and a case file. Use `--case ID` in a shared pool. The [worker walkthrough](workers.md) shows the required IDs, timestamps and retry rules.

| Command | Purpose |
| --- | --- |
| `post` | Submit a typed input with `--id` and expected revision `--at`. |
| `pending` | List work and timers. Add `--ready` to see work ready now. |
| `claim` | Reserve a request for `--for` milliseconds. |
| `ack` / `defer` | Acknowledge delivery or postpone until `--due`. Supply `--token` for a claimed request. |
| `schedule` / `tick` | Queue an event with `--id` and `--due` or try the earliest due event. |

Use `--propose PATH` to [prepare a conditional write](workers.md#run-workers-on-separate-machines). To replay a whole log under new rules, use `upgrade OLD NEW LOG --out NEW_LOG`.

## Exit status and limits

| Status | Meaning | Next step |
| --- | --- | --- |
| 0 | Success, including an ordinary policy change | Check for `REVIEW` or `LIMITED` before deploying. |
| 1 | Failed check, flow difference, refused operation or formatting mismatch | Read the diagnostic and reproduce the input. |
| 2 | Incorrect command usage | Run the subcommand with `--help`. |
| 3 | Inconclusive analysis | Check the scope and budget. No guarantee follows. |
| 4 | Driver failure, such as a missing file | Check paths and permissions. |

Source diagnostics use ASCII, a stable code and one-based line and column numbers. `--budget N` is a positive work limit, default `200000`. Process analysis counts representative inputs, including the witnesses for [Z3 checks](decision-checks.md#symbolic-checks). Each Z3 session has a 30-second limit across its routes. A [TLC check](flow-checks.md#when-tlc-runs) has a 45-second limit. Named examples and journal histories share a separate allowance of that many steps. Each external history also has a step limit. `V207` means a step allowance ran out. Larger budgets can require more work.
