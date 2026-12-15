# What the compiler checks

A refund of 5,000 cents lands exactly on the approval limit. Does the rule send it to a manager? Could a second approval request payment again? Will the bank actually pay?

These questions need different evidence. Start with the one that matches the claim you want to make.

| Question | What to use | Limit |
| --- | --- | --- |
| Does every refund at the limit go to review? | [An `expect` rule](LANGUAGE.md#choosing-an-outcome) with `check` | Covers all matching typed inputs, including saved states that may be unreachable today. |
| What if a manager approves twice? | [Replay the history](LANGUAGE.md#named-examples-and-event-histories) or add a named example | Covers that exact starting state and sequence. |
| Can a debt disappear without a matching receipt? | [Declare a commitment](guides/commitments.md) | Checks what each event can do. Someone still has to authenticate and supply receipts. |
| Can two orders block each other? | [Explore the flow](FLOWS.md#choose-the-scope) | The answer depends on the admitted inputs, shared capacity and case count. |
| Will the new rules treat old records the same way? | [Compare versions](guides/migrations.md) | A change report is different from a successful preservation check. |
| Does the compiled decision match the rules? | [Run generated tests](guides/scala.md#check-the-compiled-decision) and [check the emitted method](guides/code-checks.md#check-the-emitted-decision) | Tests exercise selected values. Isabelle checks the exported method under explicit assumptions. |

**The bank is outside the model.** An `emit` asks your application to deliver a request. A delivery acknowledgement records that handoff. A bank receipt supplies evidence that payment happened. Only your application can establish where that receipt came from.

## Read a successful check

- **Process.** For a typed event and an optional saved state, the decision gives one answer. A commit supplies the next state and ordered requests. A refusal keeps the prior state and requests nothing. [Why a finite check can cover every comparison](guides/decision-checks.md#why-the-input-space-is-finite)
- **Flow.** A completion bound counts accepted external events for a fixed set of fresh cases. Progress assumes some enabled event happens while one is available. There is no wall-clock deadline or promise of delivery. [How a bound is established](guides/flow-checks.md)
- **Migration.** `PRESERVED` for a process means translating the result of an old decision gives the same answer as translating its inputs and applying the new decision. It covers the old input domain. [What survives an upgrade](guides/preservation.md)

A result marked `SAMPLES ONLY` covers the offered events. `SYNTAX ONLY` means the compiler still needs the associated process or versions. An inconclusive result, [exit status 3](guides/commands.md#exit-status-and-limits), leaves a question unanswered.

## Before deployment

1. Write down when a valid action **must succeed** as well as when it must fail. A program that refuses every refund can satisfy a rule that only forbids overpayment.
2. Keep independent examples for boundary values, late replies and retries. Compare each new policy against the deployed version and representative saved records.
3. Run `inspect --requirements`. Check how your application protects case identities, current revisions, shared totals and pending work. [Test concurrent writes and lost replies](guides/host.md#test-a-host).
4. For a proof build, run Isabelle on the exported files and review the inputs. `--proof` writes evidence. It does not invoke Isabelle.

## What the proofs cover

The [decision proofs](guides/code-checks.md) check the relevant source tokens, lowered decision and emitted Scala method. The optional selector proof also checks the extracted machine instructions. The [flow certificates](guides/flow-checks.md#check-a-specific-flow) cover the exported graphs, ranks or properties. [Time and input analysis](guides/inputs.md) explains how the compiler represents very large domains.

There is no end-to-end theorem from the original source bytes to native execution. The compiler implementation, parts of the translation, the surrounding application and the toolchain still require tests. The [host proofs](guides/preservation.md#host-commits) state the conditions your implementation must provide.
