# How decisions are checked

A shop can still have refunds open under yesterday's policy. A process check considers every state and event that fits the declared types, including old records the current opening rule would never create. It also checks how a fresh case starts.

A [flow check](flow-checks.md) starts from fresh cases and follows the steps the rules allow. That difference matters when a report shows a case you cannot reproduce from the start.

## Checking the refund limit

In [refunds.vow](../examples/refunds.vow), a refund that passes inspection at the limit must go to review. The compiler asks Z3, a tool for solving constraints, for inputs that exercise the comparisons in both the rule and the expectation. One example is a one-cent refund with a one-cent limit.

For that one-cent case, `amount < limit` is false, so the refund goes to review. Change the rule to `amount <= limit` and the same refund triggers a payment request. The expectation still requires review. The compiler reports `V204` and shows the input, the expected decision and the actual decision.

## Static checks

The [parser](../modules/syntax/src/main/antlr4/Vow.g4) reads a process or a library from one `.vow` file. [Resolution](../modules/kernel/src/main/scala/vow/Resolve.scala) checks declarations, port directions, nominal types, bounds, field coverage, alias collisions and required bindings. It converts field references to positions in a typed state and event. Independent diagnostics accumulate before the next stage.

The [loader](../modules/driver/src/main/scala/vow/driver/Workspace.scala) reads each library once per process and resolves dependencies before their importers. [Module resolution](../modules/kernel/src/main/scala/vow/Modules.scala) checks all declarations, including unselected ones. A shared type keeps the name of its defining module and its original type name through aliases. The compiler checks the resulting process as one decision. Other processes that import the same library have independent checks.

For a process with imports, the lock starts with `vow-lock 1`. Each following line contains the module name, the word `version`, its version number and the lowercase hexadecimal SHA-256 of its UTF-8 source, separated by single spaces. Entries are sorted by module name. Every line ends in LF.

The process digest is SHA-256 of the lowercase hexadecimal source digest, one LF and the exact lock contents. Moving the directory preserves the digest. Editing a comment in a transitive dependency changes it. Inspection computes this digest from the libraries on disk even when the saved lock is stale.

Every source event must have an explicit opening or handler. A general rejection covers missing state and event combinations. A missing default fails parsing. The [checker](../modules/kernel/src/main/scala/vow/Verify.scala) rejects overlapping handlers, impossible branches and impossible expectations. A guarded handler with an `else` occupies the whole state and event combination.

Expectations constrain the actual result even when a handler is missing and the default would apply. They cover every well-typed state matching their pattern. This includes states created by an earlier release.

## Why the input space is finite

The refund amount and the approval limit each range from 1 to 50,000 cents. That gives 2.5 billion pairs. For a successful inspection, two comparisons separate all those pairs into three groups.

| Amount compared with limit | Rule allows automatic payment | Expectation requires review |
| --- | --- | --- |
| Below | Yes | The expectation does not apply. |
| Equal | No | Yes |
| Above | No | The expectation does not apply. |

The rule sends both equal and higher amounts to review. The written expectation specifically protects equality. One example from each group covers these comparisons for a successful inspection. The [full report](install.md#1-check-the-rule) also counts inputs for the other events.

The [encoder](../modules/driver/src/main/scala/vow/driver/SmtQuery.scala) gives each field a variable in a finite domain.

| Field | What the solver can choose |
| --- | --- |
| Bounded integer or decimal | Every value in the declared range, in storage units. Arithmetic uses exact integers and checks the result against the destination bounds. |
| Choice | Any declared member. A policy call follows the branches for those members. |
| Optional value or bounded sequence | A distinct number for each legal list, including empty lists, repeated items and different orders. |
| Opaque key | Up to one distinct identity per occurrence of its type. Only equality matters. A name such as `sampleDrawingId1` identifies a witness. |
| Instant | A rank for each timestamp. Tied timestamps share a rank. The language can compare or copy timestamps. Fixed timestamp literals in examples are replayed separately. |

A state and event without fields have only one input. Pairs without a rule or a commitment check use the declared fallback.

## Symbolic checks

The compiler asks [Z3](https://theory.stanford.edu/~nikolaj/programmingz3.html) to cover every active state and event pair with fields, including those in flow participants. The size of an integer range has no bearing on whether Z3 runs.

1. The [encoder](../modules/kernel/src/main/scala/vow/Symbolic.scala) collects the questions that can change the verdict. Does each complete guard match? Is each calculation in bounds? Do the fields in an expectation or commitment agree?
2. Z3 supplies an input and the answers. The compiler checks the types and replays the answers. It excludes all other inputs with that same combination of answers.
3. When Z3 reports that no uncovered input remains, the checker uses those witnesses to find overlaps, uncovered cases, impossible branches and broken requirements. It checks the next state, ordered requests and rejection codes. The [generated tests](code-checks.md#checking-generated-code) can also include additional concrete samples.

For example, `n * 1` stays in `Int[0..2147483647]` everywhere. The calculation `n + 1` fails at exactly one value. Z3 can find that value directly. The checker reports `V211` with the actual operands.

A missing solver, timeout, unknown answer, invalid witness or exhausted budget leaves the check inconclusive. A single guard with 32 yes-or-no tests can have just two results. Many independent guards can still produce exponentially many combinations.

[Isabelle](../proofs/Symbolic_Check.thy) proves that the observations include complete handler and expectation guards and that each blocking clause removes exactly the observed region. If no region remains and the encoding preserves the guard results, the witnesses cover every possible selection of handlers. The translation to SMT, the choice of extra observations for outputs and obligations, and Z3's answer about emptiness remain trusted.

Version comparisons use one joint partition. An old rule that returns `n` and a new one that returns zero agree at zero. Comparing just one input from each version could miss the change. The joint check also asks whether the outputs agree. A migration compares the translated old result against the new decision on translated inputs.

## What an example establishes

A [named example](language.md#named-examples-and-event-histories) fixes an initial state and an ordered sequence of input events and required results. The [replay evaluator](../modules/kernel/src/main/scala/vow/Scenario.scala) carries committed states forward and preserves the prior state on rejection. A supplied initial state may be hypothetical. Successfully replaying it does not prove that the process can reach that state from a fresh case.

During comparison, the compiler rechecks each previous example on its exact inputs, including values outside the representative sample. For a migration, it translates those inputs and the required outcomes first. The first changed step breaks the prior example. The compiler also reports edits to the set of named examples even if the answers are preserved.

The generated tests exercise each recorded step from its expected prior state. The `example_replay` lemma in [Decision_Coverage.thy](../proofs/Decision_Coverage.thy) shows why this suffices for a deterministic decision. Agreement on every state and event visited by the reference run implies the same final state and ordered answers for that sequence. This result is conditional on the supplied step functions. It says nothing about event delivery or other histories.

## Why a commitment survives a sequence

The [commitment checker](../modules/kernel/src/main/scala/vow/Commitment.scala) reads the name and protected terms of an open commitment from the saved state. For a credit, those terms might be the account and amount. Each duty has its own pending states. For a commitment with a single settlement receipt, the checker applies the following local conditions to every representative input.

1. Issuing a commitment must save a pending state with the agreed terms. Reject attempts to issue it outside the declared route.
2. A matching receipt must close the commitment. Reject mismatched receipts, receipts before issue and duplicates after closure.
3. Every other step must leave the commitment unchanged. A refusal keeps the prior state.

The checker includes the issue route and the receipt route for **every** pending state even if the author omitted a handler. Default rejection cannot satisfy a required issue or settlement. Other omitted routes reject and therefore preserve the duty. Comparing terms needs only the typed equalities covered by the representative inputs. The checker includes hypothetical saved states, so a counterexample need not be reachable from the opening event.

By induction, once issued, the original terms survive any finite prefix without a matching receipt. The [Isabelle lemmas](../proofs/Decision_Coverage.thy) `keep_until_receipt` and `settle_after_upgrade` establish that implication and its extension across one upgrade, assuming the local rules and preservation of the open terms. These are safety and conditional response guarantees. They establish no time bound or eventual arrival of external evidence.

### Progress, cancellation and compensation

The [lifecycle checker](../modules/kernel/src/main/scala/vow/Lifecycle.scala) checks a single authoritative balance per duty. At issue, the balance equals the original quantity. A matching partial report must lower the balance, keep the same pending state and preserve the original quantity and other protected terms. Equal and larger reports must be rejected.

The balance checks compare field values. Any rule that also calculates a result uses the full domain of each affected numeric type. The checker includes a progress route in every pending state.

For example, the reports 8, 8, 10 and 5 on an order of 12 leave 5 outstanding. The [Isabelle lemma](../proofs/Decision_Coverage.thy) `reported_balance` proves that, given the local minimum rule, the result after any finite sequence of matching reports is the minimum of the initial balance and all reports. With a positive starting balance and positive updates, a report alone cannot complete the order.

A final receipt must match the outstanding balance. An authorized cancellation instead transfers that exact balance to the release record. If the declaration names compensation, this same record opens the replacement duty.

The `compensate_remainder` lemma assumes that transfer rule and proves the credit equals the unfulfilled quantity after any such sequence. With ordinary progress reports alone, the quantity already fulfilled plus that credit equals the original amount. The checker requires a matching compensation receipt to close the new duty. It enumerates the eligible cancellation and compensation routes even when a handler is missing.

The [tests](../modules/driver/src/test/scala/vow/driver/LifecycleTest.scala) cover duplicate reports, work during cancellation, stale confirmations, premature closure and altered settlement evidence. The guarantees apply to a case starting with a valid issue and using each committed state in order. The host must authenticate the balance reports, serialize changes and protect saved records. This check cannot prove the accuracy of a warehouse count, enforce allocation across cases or infer a correction from an increased balance.

### Checking corrections

The [journal](journal.md) needs the current credit for each earlier progress report. Two books with the same balance can give different answers to the same correction. The finite comparison of handlers cannot establish the result of every possible history.

[JournalRules](../modules/kernel/src/main/scala/vow/JournalRules.scala) keeps accepted entries in order and indexes credits by report ID. While the duty is pending, the balance plus the sum of those credits equals the current total.

- A progress report credits the decrease in the balance.
- An amendment changes the balance by the change in the total.
- A correction adds back the previous credit and subtracts the replacement. A reversal sets the replacement to zero. Both refer to the current credit for that receipt, even after earlier corrections.

The implementation uses 64-bit intermediate calculations on bounded 32-bit quantities. Adjustments must leave a positive balance within the new total. The [Isabelle proof](../proofs/Journal.thy) establishes the balance equation for the abstract sequence of updates and proves that a reversal restores exactly the selected credit. It assumes the selected index identifies the intended report. It does not verify the Scala index, the sender or persistence.

The [journal tests](../modules/driver/src/test/scala/vow/driver/JournalTest.scala) cover conflicting IDs, rejected posts, integer limits, changes during cancellation and two histories with equal balances. The compiler checks the declared sources and replays the exact inputs of named histories. These checks cover no unrecorded actions at the press or depot.

### What the clock can establish

The [deadline checker](../modules/kernel/src/main/scala/vow/Deadline.scala) adds the due time to the terms that must survive every step while open. The receipt must match the explicit `keep` fields and any current balance. It need not echo the due time.

The checker considers the clock event in each pending state even if the program lacks a handler there. The first reading past the boundary must move the case to the overdue state. All other checks must reject. No other event may set or clear the overdue marker while the duty remains open.

Every matching final fulfillment receipt must settle according to the declared timestamp and original deadline. The two possible results retain the terms, due time and receipt timestamp. The checker also refuses transitions that fabricate a settlement or rewrite that record. A required side effect such as a support request needs a separate expectation.

The Isabelle lemmas `deadline_boundary`, `clock_replay` and `receipt_after_checks` cover equality at the cutoff and the consequences of the local rules. After a finite sequence of checks an open case is overdue exactly when it was already overdue or some reading crossed the boundary. The classification of a subsequent matching receipt is independent of those checks.

Neither result requires the readings to increase. They assume the host supplies the saved state and timestamp values. There is no guarantee of clock accuracy, timer delivery or receipt authenticity.

## Evidence for the input analysis

- [Arithmetic.thy](../proofs/Arithmetic.thy) proves that for two nonnegative integer ranges, checking all four endpoint combinations suffices to bound addition, subtraction and multiplication throughout both ranges. It also proves that the intermediate result for nonnegative 32-bit operands fits a signed 64-bit integer. This covers the arithmetic behind calculated migration fields. A calculation can still fail its declared target range.
- [Representatives.thy](../proofs/Representatives.thy) proves that ranking a finite set of natural numbers within a gap fits the chosen prefix and preserves order and equality. The lemmas `choice_rows_exact`, `choice_rows_size` and `choice_widening` establish that the product contains exactly the well-typed rows, its size is the product of the lengths, and extending each set of names retains all old rows. Its agreement theorem requires both evaluators to commute with a shared encoding that distinguishes the two results.
- [RepresentativeTest](../modules/kernel/src/test/scala/vow/RepresentativeTest.scala) compares ordering profiles against exhaustive enumeration on small domains. [ChangeTest](../modules/driver/src/test/scala/vow/driver/ChangeTest.scala) exercises 220 edits, including removed work, omitted guards and harmless reordering.
