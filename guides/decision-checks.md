# How decisions are checked

A process can see an old state that its current opening rule would never create. The checker therefore asks what happens for **any well-typed state and event**, including the start of a fresh case. A [flow](flow-checks.md) asks a different question about states reachable from the start.

## Static checks

The [parser](../modules/syntax/src/main/antlr4/Vow.g4) reads a process or a library from one `.vow` file. [Resolution](../modules/kernel/src/main/scala/vow/Resolve.scala) checks declarations, port directions, nominal types, bounds, field coverage, alias collisions and required bindings. It converts field references to positions in a typed state and event. Independent diagnostics accumulate before the next stage.

The [loader](../modules/driver/src/main/scala/vow/driver/Workspace.scala) reads each library once per process and resolves dependencies before their importers. [Module resolution](../modules/kernel/src/main/scala/vow/Modules.scala) checks all declarations, including unselected ones. A shared type keeps the name of its defining module and its original type name through aliases. The compiler checks the resulting process as one decision. Other processes that import the same library have independent checks.

For a process with imports, the lock starts with `vow-lock 1`. Each following line contains the module name, the word `version`, its version number and the lowercase hexadecimal SHA-256 of its UTF-8 source, separated by single spaces. Entries are sorted by module name. Every line ends in LF.

The process digest is SHA-256 of the lowercase hexadecimal source digest, one LF and the exact lock contents. Moving the directory preserves the digest. Editing a comment in a transitive dependency changes it. Inspection computes this digest from the libraries on disk even when the saved lock is stale.

Every source event must have an explicit opening or handler. A general rejection covers missing state and event combinations. A missing default fails parsing. The [checker](../modules/kernel/src/main/scala/vow/Verify.scala) rejects overlapping handlers, impossible branches and impossible expectations. A guarded handler with an `else` occupies the whole state and event combination.

Expectations constrain the actual result even when a handler is missing and the default would apply. They cover every well-typed state matching their pattern. This includes states created by an earlier release.

## Why the input space is finite

Consider two amount fields ranging from 1 to 50,000, with a threshold of 100. If the rules only compare the amounts and the threshold, these five values are enough.

| Values | What they represent |
| --- | --- |
| 1 and 2 | Two different amounts below 100, in either order. Reuse 1 for equality. |
| 100 | Exactly the boundary. |
| 101 and 102 | The same three relationships above 100. |

Every pair of real amounts has the same comparison results as some pair in that table. The choice of 1 as a witness tells you nothing about how often a one-cent refund occurs.

The [checker](../modules/kernel/src/main/scala/vow/Semantics.scala) applies this idea to each state and event.

1. Collect integer constants from tests and outputs. A comparison uses constants from both versions and any migration rules.
2. For each bounded integer type with `n` fields on this state and event, keep each in-range constant and up to `n` distinct values from every gap in the bounded domain. At most `n` distinct field values can occupy a gap at once.
3. For an instant type with `n` fields, take millisecond values from zero through `n - 1`. Rank the distinct timestamps in any input from earliest to latest. Equal timestamps receive the same rank. Every comparison and field copy respects these ranks because rules and migrations cannot use fixed timestamps or calculate with instants. Concrete examples run separately with their exact values.
4. For an opaque key type with `n` occurrences, use `n` symbolic identities. Keys can only be compared for equality. Seeing `@DrawingId0` in a diagnostic means a representative identity.
5. For a named choice, use all declared members. A state with three possible channels and two possible formats paired with an event carrying one of three channels has 18 combinations. The checker includes mismatches between the two channels.
6. Calculate the Cartesian product size before iterating. If the remaining budget cannot cover the product, report an unresolved check. Never claim success from a partial search.
7. Check every guard, the selected outcome and the required outcomes. Compare the next state, all request arguments, their order and refusal codes. An event with no handlers or expectations in a state has the explicit default result.

String operations, implicit clocks or external lookups would invalidate this argument. They require a new verification method before entering the language.

### When ordering alone is insufficient

Two values can lie in the same interval yet give different results under addition. For a type used in arithmetic, the checker enumerates **every value** of that type on active routes. The comparison includes calculated types from both versions and the mapping.

Integer calculations use 64-bit intermediates before checking the destination bounds. The largest product of two nonnegative signed 32-bit operands fits in a signed 64-bit integer. Decimal addition and subtraction operate on exact minor units. For migration calculations, the validator also checks the corners of the operand intervals, including for records no handler emits.

Each conditional contributes its comparison and both result constants to the partition. For an optional choice or bounded sequence, the checker enumerates all lists from length zero through the limit. It computes the product size before expanding the lists. [Arithmetic tests](../modules/driver/src/test/scala/vow/driver/MathTest.scala) cover overflow, a single-value migration change and refusal to expand an excessive domain.

## What an example establishes

A [named example](../LANGUAGE.md#named-examples-and-event-histories) fixes an initial state and an ordered sequence of input events and required results. The [replay evaluator](../modules/kernel/src/main/scala/vow/Scenario.scala) carries committed states forward and preserves the prior state on rejection. A supplied initial state may be hypothetical. Successfully replaying it does not prove that the process can reach that state from a fresh case.

During comparison, the compiler rechecks each previous example on its exact inputs, including values outside the representative sample. For a migration, it translates those inputs and the required outcomes first. The first changed step breaks the prior example. The compiler also reports edits to the set of named examples even if the answers are preserved.

The generated tests exercise each recorded step from its expected prior state. The `example_replay` lemma in [Decision_Coverage.thy](../proofs/Decision_Coverage.thy) shows why this suffices for a deterministic decision. Agreement on every state and event visited by the reference run implies the same final state and ordered answers for that sequence. This result is conditional on the supplied step functions. It says nothing about event delivery or other histories.

## Why a commitment survives a sequence

The [commitment checker](../modules/kernel/src/main/scala/vow/Commitment.scala) reads an open duty from a saved state as its name and a tuple of protected terms. Each duty has its own pending states. For a commitment with a single settlement receipt, the checker applies the following local conditions to every representative input.

1. The declared issue must commit a pending state with the terms from the issuing state and event. Other attempts to issue must be rejected.
2. A matching receipt must commit a state without that duty. Wrong terms, receipts before issue and duplicate receipts while closed require rejection.
3. Every other step must preserve the open duty and its exact terms, or preserve its absence. Rejection retains the prior state.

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

The [journal](../JOURNAL.md) needs the current credit for each earlier progress report. Two books with the same balance can give different answers to the same correction. The finite comparison of handlers cannot establish the result of every possible history.

[JournalRules](../modules/kernel/src/main/scala/vow/JournalRules.scala) keeps accepted entries in order and indexes credits by report ID. While the duty is pending, the balance plus the sum of those credits equals the current total.

- A progress report credits the decrease in the balance.
- An amendment changes the balance by the change in the total.
- A correction adds back the previous credit and subtracts the replacement. A reversal sets the replacement to zero. Both refer to the current credit for that receipt, even after earlier corrections.

The implementation uses 64-bit intermediate calculations on bounded 32-bit quantities. Adjustments must leave a positive balance within the new total. The [Isabelle proof](../proofs/Journal.thy) establishes the balance equation for the abstract sequence of updates and proves that a reversal restores exactly the selected credit. It assumes the selected index identifies the intended report. It does not verify the Scala index, the sender or persistence.

The [journal tests](../modules/driver/src/test/scala/vow/driver/JournalTest.scala) cover conflicting IDs, rejected posts, integer limits, changes during cancellation and two histories with equal balances. The compiler checks the declared sources and replays the exact inputs of named histories. These checks cover no unrecorded actions at the press or depot.

### What the clock can establish

The [deadline checker](../modules/kernel/src/main/scala/vow/Deadline.scala) adds the due time to the terms that must survive every step while open. The receipt must match the explicit `keep` fields and any current balance. It need not echo the due time.

The checker enumerates the clock event in each pending state even if the program lacks a handler there. The first reading past the boundary must move the case to the overdue state. All other checks must reject. No other event may set or clear the overdue marker while the duty remains open.

Every matching final fulfillment receipt must settle according to the declared timestamp and original deadline. The two possible results retain the terms, due time and receipt timestamp. The checker also refuses transitions that fabricate a settlement or rewrite that record. A required side effect such as a support request needs a separate expectation.

The Isabelle lemmas `deadline_boundary`, `clock_replay` and `receipt_after_checks` cover equality at the cutoff and the consequences of the local rules. After a finite sequence of checks an open case is overdue exactly when it was already overdue or some reading crossed the boundary. The classification of a subsequent matching receipt is independent of those checks.

Neither result requires the readings to increase. They assume the host supplies the saved state and timestamp values. There is no guarantee of clock accuracy, timer delivery or receipt authenticity.

## Evidence for the input analysis

- [Arithmetic.thy](../proofs/Arithmetic.thy) proves that for two nonnegative integer ranges, checking all four endpoint combinations suffices to bound addition, subtraction and multiplication throughout both ranges. It also proves that the intermediate result for nonnegative 32-bit operands fits a signed 64-bit integer. This covers the arithmetic behind calculated migration fields. A calculation can still fail its declared target range.
- [Representatives.thy](../proofs/Representatives.thy) proves that ranking a finite set of natural numbers within a gap fits the chosen prefix and preserves order and equality. The lemmas `choice_rows_exact`, `choice_rows_size` and `choice_widening` establish that the product contains exactly the well-typed rows, its size is the product of the lengths, and extending each set of names retains all old rows. Its agreement theorem requires both evaluators to commute with a shared encoding that distinguishes the two results.
- [RepresentativeTest](../modules/kernel/src/test/scala/vow/RepresentativeTest.scala) compares ordering profiles against exhaustive enumeration on small domains. [ChangeTest](../modules/driver/src/test/scala/vow/driver/ChangeTest.scala) exercises 220 edits, including removed work, omitted guards and harmless reordering.
