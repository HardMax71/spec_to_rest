# What the compiler checks

The verification unit is a single decision. Given an optional saved state and a typed event, there must be exactly one result. A successful result contains a new state and an ordered list of requests. A refusal retains the saved state and contains no requests. The same inputs must give the same result.

## Static checks

The [parser](modules/syntax/src/main/antlr4/Vow.g4) accepts one edition 1 process per `.vow` file and declarations in `.vow` files. [Resolution](modules/kernel/src/main/scala/vow/Resolve.scala) checks declarations, port directions, nominal types, bounds, field coverage, alias collisions and required bindings. It converts field references to positions in a typed state and event. Independent diagnostics accumulate before the next stage.

The [loader](modules/driver/src/main/scala/vow/driver/Workspace.scala) reads each library once per process and resolves dependencies before their importers. [Module resolution](modules/kernel/src/main/scala/vow/Modules.scala) checks all declarations, including unselected ones. A shared type keeps the name of its defining module and its original type name through aliases. The compiler checks the resulting process as one decision. Other processes that import the same library have independent checks.

For a process with imports, the lock starts with `vow-lock 1`. Each following line contains the module name, the word `version`, its version number and the lowercase hexadecimal SHA-256 of its UTF-8 source, separated by single spaces. Entries are sorted by module name. Every line ends in LF. The process digest is SHA-256 of the lowercase hexadecimal source digest, one LF and the exact lock contents. Moving the directory preserves the digest. Editing a comment in a transitive dependency changes it. Inspection computes this digest from the libraries on disk even when the saved lock is stale.

Every source event must have an explicit opening or handler. A general rejection covers missing state and event combinations. A missing default fails parsing. The [checker](modules/kernel/src/main/scala/vow/Verify.scala) rejects overlapping handlers, impossible branches and impossible expectations. A guarded handler with an `else` occupies the whole state and event combination.

Expectations constrain the actual result even when a handler is missing and the default would apply. They cover every well-typed state matching their pattern. This includes states created by an earlier release. A valid claim can still be incomplete. For example, "never request too much" would allow a program that refuses every refund. Also state when a valid refund must be requested.

## Why the input space is finite

Edition 1 handler guards compare fields with one another or with constants of the same type. A move can copy a field, supply a constant, select a value or calculate a bounded result. Comparisons admit a finite set of representatives. Arithmetic requires additional checks.

Suppose two fields have the same type, an amount between 1 and 50000. The only constant in the program is 100. Keep 100. From each interval on either side take the first two available values. Now 1 and 2 can stand for any two distinct amounts below 100 in either order. The pair (1, 1) represents equality below 100. Values 101 and 102 do the same above 100. A representative is a witness for an input pattern. It is not a frequency estimate.

[The implementation](modules/kernel/src/main/scala/vow/Semantics.scala) does the following.

1. Collect integer constants from tests and outputs. A comparison uses constants from both versions and any migration rules.
2. For each bounded integer type with `n` fields on this state and event, keep each in-range constant and up to `n` distinct values from every gap in the bounded domain. At most `n` distinct field values can occupy a gap at once.
3. For an instant type with `n` fields, take millisecond values from zero through `n - 1`. Rank the distinct timestamps in any input from earliest to latest. Equal timestamps receive the same rank. Every comparison and field copy respects these ranks because rules and migrations cannot use fixed timestamps or calculate with instants. Concrete examples run separately with their exact values.
4. For an opaque key type with `n` occurrences, use `n` symbolic identities. Keys can only be compared for equality. Seeing `@DrawingId0` in a diagnostic means a representative identity.
5. For a named choice, use all declared members. A state with three possible channels and two possible formats paired with an event carrying one of three channels has 18 combinations. The checker includes mismatches between the two channels.
6. Calculate the Cartesian product size before iterating. If the remaining budget cannot cover the product, report an unresolved check. Never claim success from a partial search.
7. Check every guard, the selected outcome and the required outcomes. Compare the next state, all request arguments, their order and refusal codes. An event with no handlers or expectations in a state has the explicit default result.

String operations, implicit clocks or external lookups would invalidate this argument. They require a new verification method before entering the language.

### When ordering alone is insufficient

Two values can lie in the same interval yet give different results under addition. For a type used in arithmetic, the checker enumerates **every value** of that type on active routes. The comparison includes calculated types from both versions and the mapping. Integer calculations use 64-bit intermediates before checking the destination bounds. The largest product of two nonnegative signed 32-bit operands fits in a signed 64-bit integer. Decimal addition and subtraction operate on exact minor units. For migration calculations, the validator also checks the corners of the operand intervals, including for records no handler emits.

Each conditional contributes its comparison and both result constants to the partition. For an optional choice or bounded sequence, the checker enumerates all lists from length zero through the limit. It computes the product size before expanding the lists. [Arithmetic tests](modules/driver/src/test/scala/vow/driver/MathTest.scala) cover overflow, a single-value migration change and refusal to expand an excessive domain.

## Why a commitment survives a sequence

The [commitment checker](modules/kernel/src/main/scala/vow/Commitment.scala) reads an open duty from a saved state as its name and a tuple of protected terms. Each duty has its own pending states. For a commitment with a single settlement receipt, the checker applies the following local conditions to every representative input.

1. The declared issue must commit a pending state with the terms from the issuing state and event. Other attempts to issue must be rejected.
2. A matching receipt must commit a state without that duty. Wrong terms, receipts before issue and duplicate receipts while closed require rejection.
3. Every other step must preserve the open duty and its exact terms, or preserve its absence. Rejection retains the prior state.

The checker includes the issue route and the receipt route for **every** pending state even if the author omitted a handler. Default rejection cannot satisfy a required issue or settlement. Other omitted routes reject and therefore preserve the duty. Comparing terms needs only the typed equalities covered by the representative inputs. The checker includes hypothetical saved states, so a counterexample need not be reachable from the opening event.

By induction, once issued, the original terms survive any finite prefix without a matching receipt. The [Isabelle lemmas](proofs/Decision_Coverage.thy) `keep_until_receipt` and `settle_after_upgrade` establish that implication and its extension across one upgrade, assuming the local rules and preservation of the open terms. These are safety and conditional response guarantees. They establish no time bound or eventual arrival of external evidence.

### Progress, cancellation and compensation

The [lifecycle checker](modules/kernel/src/main/scala/vow/Lifecycle.scala) checks a single authoritative balance per duty. At issue, the balance equals the original quantity. A matching partial report must lower the balance, keep the same pending state and preserve the original quantity and other protected terms. Equal and larger reports must be rejected. The balance checks compare field values. Any rule that also calculates a result uses the full domain of each affected numeric type. The checker includes a progress route in every pending state.

For example, the reports 8, 8, 10 and 5 on an order of 12 leave 5 outstanding. The [Isabelle lemma](proofs/Decision_Coverage.thy) `reported_balance` proves that, given the local minimum rule, the result after any finite sequence of matching reports is the minimum of the initial balance and all reports. With a positive starting balance and positive updates, a report alone cannot complete the order.

A final receipt must match the outstanding balance. An authorized cancellation instead transfers that exact balance to the release record. If the declaration names compensation, this same record opens the replacement duty. The `compensate_remainder` lemma assumes that transfer rule and proves the credit equals the unfulfilled quantity after any such sequence. With ordinary progress reports alone, the quantity already fulfilled plus that credit equals the original amount. The checker requires a matching compensation receipt to close the new duty. It enumerates the eligible cancellation and compensation routes even when a handler is missing.

The [tests](modules/driver/src/test/scala/vow/driver/LifecycleTest.scala) cover duplicate reports, work during cancellation, stale confirmations, premature closure and altered settlement evidence. The guarantees apply to a case starting with a valid issue and using each committed state in order. The host must authenticate the balance reports, serialize changes and protect saved records. This check cannot prove the accuracy of a warehouse count, enforce allocation across cases or infer a correction from an increased balance.

### Checking corrections

The [journal](JOURNAL.md) needs the current credit for each earlier progress report. Two books with the same balance can give different answers to the same correction. The finite comparison of handlers cannot establish the result of every possible history.

[JournalRules](modules/kernel/src/main/scala/vow/JournalRules.scala) keeps accepted entries in order and indexes credits by report ID. While the duty is pending, the balance plus the sum of those credits equals the current total.

- A progress report credits the decrease in the balance.
- An amendment changes the balance by the change in the total.
- A correction adds back the previous credit and subtracts the replacement. A reversal sets the replacement to zero. Both refer to the current credit for that receipt, even after earlier corrections.

The implementation uses 64-bit intermediate calculations on bounded 32-bit quantities. Adjustments must leave a positive balance within the new total. The [Isabelle proof](proofs/Journal.thy) establishes the balance equation for the abstract sequence of updates and proves that a reversal restores exactly the selected credit. It assumes the selected index identifies the intended report. It does not verify the Scala index, the sender or persistence.

The [journal tests](modules/driver/src/test/scala/vow/driver/JournalTest.scala) cover conflicting IDs, rejected posts, integer limits, changes during cancellation and two histories with equal balances. The compiler checks the declared sources and replays the exact inputs of named histories. These checks cover no unrecorded actions at the press or depot.

### What the clock can establish

The [deadline checker](modules/kernel/src/main/scala/vow/Deadline.scala) adds the due time to the terms that must survive every step while open. The receipt must match the explicit `keep` fields and any current balance. It need not echo the due time. The checker enumerates the clock event in each pending state even if the program lacks a handler there. The first reading past the boundary must move the case to the overdue state. All other checks must reject. No other event may set or clear the overdue marker while the duty remains open.

Every matching final fulfillment receipt must settle according to the declared timestamp and original deadline. The two possible results retain the terms, due time and receipt timestamp. The checker also refuses transitions that fabricate a settlement or rewrite that record. A required side effect such as a support request needs a separate expectation.

The Isabelle lemmas `deadline_boundary`, `clock_replay` and `receipt_after_checks` cover equality at the cutoff and the consequences of the local rules. After a finite sequence of checks an open case is overdue exactly when it was already overdue or some reading crossed the boundary. The classification of a subsequent matching receipt is independent of those checks. Neither result requires the readings to increase. They assume the host supplies the saved state and timestamp values. There is no guarantee of clock accuracy, timer delivery or receipt authenticity.

## What an example establishes

A [named example](LANGUAGE.md#named-examples-and-event-histories) fixes an initial state and an ordered sequence of input events and required results. The [replay evaluator](modules/kernel/src/main/scala/vow/Scenario.scala) carries committed states forward and preserves the prior state on rejection. A supplied initial state may be hypothetical. Successfully replaying it does not prove that the process can reach that state from a fresh case.

During comparison, the compiler rechecks each previous example on its exact inputs, including values outside the representative sample. For a migration, it translates those inputs and the required outcomes first. The first changed step breaks the prior example. The compiler also reports edits to the set of named examples even if the answers are preserved.

The generated tests exercise each recorded step from its expected prior state. The `example_replay` lemma in [Decision_Coverage.thy](proofs/Decision_Coverage.thy) shows why this suffices for a deterministic decision. Agreement on every state and event visited by the reference run implies the same final state and ordered answers for that sequence. This result is conditional on the supplied step functions. It says nothing about event delivery or other histories.

## Checking generated code

The [test generator](modules/kernel/src/main/scala/vow/ScalaChecks.scala) asks the reference evaluator for the decision on each representative input. It writes these answers into a separate Scala file. For a state and event pair without a handler or expectation, the only possible answer is the declared default. The suite exercises one valid input for each such pair, including events on a new case.

For processes with commitments, the generated suites also compare the outstanding duties read by `pending` on each saved input against those computed by the reference evaluator. Migration replays run the same check on converted states.

For a named history, the [generated checks](modules/kernel/src/main/scala/vow/JournalChecks.scala) compare the decision and revision after each post, restore the accepted posts and compare the entries and credit index. Migration suites also check each translated post and the upgraded book. The simulator and generated decision share the journal rules. A mistake in those shared rules can affect both, so independently written expected outcomes matter.

The suite checks the source hash before running a case, including when a developer reused a version number. Migration suites also check the source hashes for both versions and the mapping. A converter refuses to use a target decision from a different source revision.

The test calls the public constructors and checks that they preserve the sampled values. It then calls the compiled `decide` function and compares the entire result, including the next state, the order and arguments of every outgoing request, and the rejection reason. A regression test deliberately swaps two requests in generated code and verifies that the suite reports the mismatch.

The [migration test generator](modules/kernel/src/main/scala/vow/ScalaMigrationChecks.scala) records expected values with the reference evaluator before the converter is compiled. It exercises the converter in two ways.

- **Direct conversions** check two case keys and every old state, event and request alternative. Start with low bounds, zero milliseconds for each instant, one symbolic identity per key type and the first member of each choice. Vary one field at a time to test the high bound, the maximum timestamp, a second identity or every remaining choice. Include distinct records from the old inputs and outcomes as well. This catches a swapped field in a queued request even if no current rule emits that request.
- **Decision replays** pass old states and events through the compiled converter, then call the new decision. The expected answer comes from running the old decision in the reference evaluator and translating its outcome there. Replay all comparison inputs and one input per skipped default pair. A failed conversion stops the run, so a failed state conversion cannot become a fresh case.

This comparison can catch mistakes in code generation that checking the source alone would miss. Both paths share the resolved program, so a mistake in resolution can affect both. Keep independently written examples and expectations. A passing run establishes agreement on the tested inputs. It cannot certify arbitrary edits to the target or recover an unstated business requirement.

### Check the emitted decision

A generated test observes specific inputs. You can also check the structure of the whole decision method, including branches a test may never take. From an extracted bundle, run the following commands with Isabelle2025-2 on the build machine.

```sh
set -e
check=$(mktemp -d)
./vow build examples/packing/v2.vow --out "$check" --proof
cmp examples/packing/v2.vow "$check/Vow_PackDecision.vowsrc"
cp proofs/Decision.thy proofs/Frontend.thy "$check/"
printf 'session Check_Pack = HOL +\n  theories Vow_PackDecision\n' > "$check/ROOT"
isabelle build -j 1 -o threads=2 -D "$check"
```

The build writes a copy of the input and a [proof file](modules/kernel/src/main/scala/vow/DecisionProof.scala) beside the Scala decision and tests. The `cmp` command checks the snapshot against the file you reviewed. Run Isabelle to check the proof. Regenerate the bundle after any edit, including changes to imports.

[Frontend.thy](proofs/Frontend.thy) reads the process from `start` through `otherwise reject` and the closing brace. It compares the tokens with the exported syntax, ignoring whitespace and comments. Using the linked field layouts, it independently binds state and event fields, resolves aliases, puts arguments in declaration order and translates expressions and requests.

[Decision.thy](proofs/Decision.thy) defines two ways to choose a result. The first reads the handlers directly. The second runs a list of pattern matches, turning each `else` into an unguarded branch for the same state and event. Both skip expectations. The `lowering_correct` theorem proves that these give the same symbolic answer for every route and every assignment of truth values to the tests. The answer includes the next state and ordered requests, or the rejection reason.

Isabelle independently renders those matches, including guards, expressions and the default rejection. It reads the actual `decide` method in the adjacent Scala file and checks the lines for equality. Try changing `event.fee < 10` to `event.fee <= 10` in that file and running the last command again. The proof fails. A formatting change within the method can fail this exact comparison too.

You can also change `fee < 0.10` to `fee <= 0.10` in the snapshot. The source check fails even if the Scala file is untouched. The proof trusts the readers, linked declarations and type information, and the interpretation of Scala expressions. It does not check the import resolver, surrounding Scala declarations, journal, migration code or native toolchain. Keep the executable tests for those parts.

### Check native branch selection

The optional [native selector](modules/kernel/src/main/scala/vow/NativeDispatch.scala) chooses the first matching branch. For example, a packing fee below ten minor units goes to a different branch from a fee of exactly ten. The guard values and the order in which the branches are tested both matter.

A proof build also writes `PackDecision.S` and `Vow_PackDecision_Native.thy`. To check the assembled instructions on both supported architectures, run this from the extracted bundle. It requires Clang, [LLVM objcopy](https://llvm.org/docs/CommandGuide/llvm-objcopy.html) and Isabelle2025-2 on the build machine.

```sh
set -e
check=$(mktemp -d)
./vow build examples/packing/v2.vow --out "$check" --proof
cmp examples/packing/v2.vow "$check/Vow_PackDecision.vowsrc"
cp proofs/Decision.thy proofs/Frontend.thy proofs/Native.thy "$check/"
(
  cd "$check"
  clang -target x86_64-linux-gnu -c PackDecision.S -o x86.o
  llvm-objcopy -O binary --only-section=.text x86.o PackDecision.AMD64.bin
  clang -target aarch64-linux-gnu -c PackDecision.S -o arm.o
  llvm-objcopy -O binary --only-section=.text arm.o PackDecision.AArch64.bin
  printf 'session Check_Native = HOL +\n  theories Vow_PackDecision_Native\n' > ROOT
  isabelle build -j 1 -o threads=2 -D .
)
```

The normal `decide` method stays portable. For the native path, `decideWith(previous, input)(select)` builds a byte array and calls a selector with the signature `uint32_t select(const uint8_t *facts)`. The exported symbol in this example is `vow_Warehouse_Packing_PackDecision_select`. Each branch gets a route bit followed by one byte per guard. A mismatch leaves the row at zero. The first row containing only ones wins. The index after the last row selects the default rejection. The wrapper returns `None` for an invalid index or incompatible route.

[Native.thy](proofs/Native.thy) checks the wrapper text against the same lowered handlers as the direct method. It checks the extracted bytes, proves their decoding unique within the modeled instruction sequences and proves that the selected action agrees with the source rules for every route and assignment of guard values. Flipping a byte in either `.bin` invalidates the proof. [TargetTest](modules/driver/src/test/scala/vow/driver/TargetTest.scala) links the selector and runs both paths against the reference answers.

This is translation validation. Each build supplies its own evidence. The [seL4 verification overview](https://sel4.net/Verification/proofs.html) explains why an executable needs a separate argument beyond the source proof. [Alive2](https://pldi21.sigplan.org/details/pldi-2021-papers/5/Alive2-Bounded-Translation-Validation-for-LLVM) checks bounded transformations of LLVM IR. [CakeML](https://www.cambridge.org/core/journals/journal-of-functional-programming/article/verified-cakeml-compiler-backend/E43ED3EA740D2DF970067F4E2BB9EF7D) illustrates the larger task of verifying a compiler backend.

Here the trusted boundary includes the instruction model, calling convention, memory containing the supplied facts, evaluation of guard expressions, construction of results and final linking. The theorem covers the extracted selector. Native execution of the rest of the generated application and the compiler itself is tested.

## Comparing releases

[The comparison](modules/kernel/src/main/scala/vow/Compare.scala) first checks module and process identity, the key, type definitions, imported type aliases, declaring ports, constructor names, field names, types and order. Without a migration file, a schema difference stops the comparison with `V303`. Renumbering a module version alone leaves behavior unchanged.

For compatible shapes, compare both decisions on the same representatives. Routes defaulting to the same explicit refusal in both versions need no enumeration. A changed decision covered by a previous expectation is a broken commitment, even if the new version removed the expectation. A change to the set of expectations is also reported for review.

The report groups examples by state, event and whether a previous expectation broke. It searches the old representative graph breadth first for a short history leading to the example. If none is found, the report labels the state as hypothetical. A missing sample path does not prove a state unreachable. The graph supplies examples. The local comparison covers all typed states, including old work.

This command cannot decide whether a change is authorized, recover a missing receipt, establish global inventory safety or prove that an external worker eventually acts. It reads no production database. Compare a proposed release separately against real cases and independently authored obligations.

## Checking a migration

A valid mapping must account for every old state, event and pending request. [The validator](modules/kernel/src/main/scala/vow/Migration.scala) checks field types, ranges and choice membership, keeps every old field and prevents two alternatives from sharing a destination. These restrictions let you recover the original typed value from its translation. They cannot establish that the business meaning of a renamed field or a default is correct.

For each old state and event, including the start of a new case, the compiler compares two paths.

1. Run the old decision, then translate its result. A rejection keeps its reason. A commit translates the next state and every request in order.
2. Translate the old state and event first, then run the new decision.

[Commitment comparison](modules/kernel/src/main/scala/vow/CommitmentChange.scala) checks the source events and traces the protected fields through the mapping. It compares field positions symbolically, so two terms of the same type cannot be swapped even if a particular sample gives them equal values. Imported events retain their declaring port through local aliases. The [commitment tests](modules/driver/src/test/scala/vow/driver/CommitmentTest.scala) include a coordinated swap of all inputs and saved fields, a changed receipt source and a deleted declaration.

The same comparison checks the clock source, exact boundary, timestamp fields and the meaning of each mapped state. Mapping `DeliveredLate` to `Delivered` would change history even if both states rejected all future events. The [deadline tests](modules/driver/src/test/scala/vow/driver/DeadlineTest.scala) cover that case and swaps of same-typed timestamps.

For a partially fulfilled order, the comparison traces the original quantity and remaining balance independently through every open, fulfilled, released and compensated state. It checks each evidence source, the cancellation state restriction and the compensation identity. Renaming a saved state is safe when all these roles and the decisions survive. Swapping the two quantities in a closed record fails even when that record rejects every future event.

For a journal, the comparison also checks the ID type, duty, source identities and adjustment authorities. Each adjustable field in a pending state must map to exactly one field. The converter replays the supplied book and checks every translated state and request list. The [printing example](examples/printing/PrintDemo.scala) corrects a report after upgrading. A host must still preserve the original event log and delivery records.

`PRESERVED` requires equal results on both paths and preservation of the commitments. A discrepancy blocks generation and shows the old example, translated input, expected result and actual result. `BROKEN EXPECTATION` identifies examples that also violate a prior promise. `REVIEW` flags a difference in the resolved expectation declarations, which can include a renamed state.

For choices, each old member must still exist by name. The generated converter matches each old Scala case explicitly. The [choice tests](modules/driver/src/test/scala/vow/driver/ChoiceTest.scala) cover reordering, widening, removed members, invalid defaults and old decisions that change after widening.

The search includes old inputs newly handled by the candidate, even if they previously fell through to the default. It partitions the old ranges at constants from the mapping too. For instance, an added field initialized to 52 can make a new guard distinguish an old value of 52 even if neither program contains that literal. When both sides use the same default, the result follows directly without enumerating the route.

The handler guarantee applies to sequences of old events starting in any translated old state. For journal commands, verification covers the adjustment rules described above, named histories and the checks during conversion of a specific book. New events, newly admitted values and cases reached through those operations require their own expectations. The compiler does not inspect stored bytes, change a database or check how a downstream service interprets a request. The [migration tests](modules/driver/src/test/scala/vow/driver/MigrationTest.scala) exercise these checks. [LoanDemo](examples/loans/LoanDemo.scala) tests the generated converter on concrete records.

## Flows

[Flow](modules/kernel/src/main/scala/vow/Flow.scala) routes internal messages in order. [Explore](modules/kernel/src/main/scala/vow/Explore.scala) checks the reachable combinations of participant states starting from fresh cases. The graph records a path to each discovery. Rejected external events do not change the configuration. The search stops on an internal failure or forbidden result. Every unfinished configuration needs an accepted successor.

Completed configurations get rank zero. A predecessor gets one plus the maximum successor rank once all its successors have ranks. If a configuration still lacks a rank, following unranked successors eventually repeats a configuration in the finite graph. The report shows a path and a repeatable cycle.

[Flow.thy](proofs/Flow.thy) proves that a decreasing natural rank bounds every path and precludes an infinite execution. Together with progress, it implies maximal runs end in a finish state. A separate lemma describes rollback when a suffix of a batch fails. These results assume the stated transition relation and rank conditions. They do not prove the graph construction, filesystem or adapter implementation. [Flow scope and runtime assumptions](FLOWS.md#reading-exploration-results)

### Covering open inputs

The [input analysis](modules/kernel/src/main/scala/vow/InputDomain.scala) retains every fixed offer and adds representative events on `accept` ports. A safe choice for one decision could miss a later interaction. For example, an event may need to differ from both an ID saved by the first participant and an ID saved by the last.

For keys, keep all labels in the offers. For each participant, count the most key fields it can retain in a single state. Add those counts and the largest number of key fields in any one external event. Reserve that many more names. A new event can match any live name or choose a fresh one for each distinct new value. The [extension lemma](proofs/Representatives.thy) proves that a finite supply of that size suffices to extend an injection while preserving existing assignments.

A linked message can only copy a key it received or already held. A settled step has no internal messages left, so names absent from the saved states and offers can be reused. Equality and inequality survive this renaming. Participants in separate cases only share capacity, which depends on state names. A comparison uses one supply large enough to keep both versions' records distinct. This reasoning covers the observations made by the flow commands. It would need revisiting if the language added key ordering, identity generation or cross-case lookups.

Choices, optionals and bounded sequences are enumerated. Integer and decimal literals and fixed offers split numeric ranges into gaps. The same count of live and incoming fields bounds the number of representatives needed in each gap when values can only be distinguished by equality or comparisons to constants. Calculations and ordering between fields of a retained numeric domain require its full range. The compiler checks the size of the product before it generates events.

### Ordered timestamps across events

Input refinement and final graph exploration each have their own `--budget` allowance. Refinement charges each pass against the amount left from the previous pass. If no proof fits, the result stays unresolved.

Suppose an appointment starts after admission. The rule `now >= at` always permits a start. With `now > at`, admitting someone at `9223372036854775807ms` leaves no legal start time. A few small timestamps would give the wrong explanation for this deadlock.

For equality alone, timestamps work like keys. For order within one event, ranks suffice. When a later event can compare a new time with a saved one, [Timeline](modules/kernel/src/main/scala/vow/Timeline.scala) keeps every fixed offer time and divides the range at those points. It shortens long intervals while tracking how many milliseconds are available before, between and after saved times.

1. Choose a precision `d`, starting at zero. Keep the order and equalities of the saved times. Count each gap up to `d`. These data, the participant records and all other field values form the state profile.
2. An event with at most `m` timestamps can split one gap into at most `m + 1` gaps. Count the original gap up to `k = m + (m + 1) * d` to cover every possible split at precision `d`. The [relocation theorem](proofs/Representatives.thy) shows how to move a split between two intervals that agree up to `k`. Any spare ticks fit in a gap already at its cap.
3. For at most `s` saved times, keep up to `s + (s + 1) * k` ticks per interval. In a shortened interval at least one gap reaches `k`. If `a` gaps reached `d`, the number of possible refinements there is `(k - d + 1)^a - (k - d)^a`. The checker requires all of them for every reachable profile. A version comparison tracks both records on the same timeline.
4. For exploration and temporal queries, group states by participant state names. Split groups until members can reach the same set of groups in one step. All representatives of one profile must stay together. If a check fails, try finer gaps while budget remains.

[Refinement.thy](proofs/Refinement.thy) proves that matching observations and successor groups preserve temporal formulas, including strong until. The proof assumes coverage and stability. The Scala implementation that establishes these conditions remains part of the trusted code. A witness places omitted ticks back in a long gap, so its event times can be replayed.

### Count long runs without expanding them

In the [archive search](examples/archive/Lookup.vow), each accepted page moves a cursor strictly backward. A timestamp can decrease once per millisecond. Distinguishing every possible path length would take more than nine quintillion states.

[Countdown](modules/kernel/src/main/scala/vow/Countdown.scala) uses the [size-change principle](https://researchprofiles.ku.dk/en/publications/the-size-change-principle-for-program-termination/). After the gap coverage check succeeds, the checker tries the earliest and latest saved instants and their distances to the upper endpoint. A state with no saved timestamp contributes zero. The rank adds a nonnegative offset shared by every representative of the same profile.

In the simplest case, a strict decrease costs zero, a nonincrease costs one, and an arbitrary change costs `2^63`. The old offset must cover the new offset plus the cost.

A search can scan backward to find an entry, then scan forward to collect its history. No single clock direction explains both loops. The checker groups profiles that can reach each other and picks a clock for each group, starting with groups that have no exits. The first loop can use the cursor itself and the second can use its distance to the largest timestamp. Crossing to a different clock costs the full `2^63` when the destination holds a time. If the search can switch back, the two loops must pass together with a single clock. The exported proof lists the chosen clock for every row.

Some processes alternate a decrease with a review that leaves the cursor alone. For these the checker also tries a larger weight `w` equal to the number of profiles. The rank becomes `offset + w * tick`. For an edge of cost `c`, the old offset must cover the new offset plus `1 + (c - 1) * w`. A single decrease can then account for several review steps. The checker propagates bounds backward and accepts only a fixed point. Progress also requires a move from every unfinished representative. For independent cases, add their ranks.

```sh
set -e
check=$(mktemp -d)
cp proofs/Flow.thy proofs/Countdown.thy "$check/"
printf 'session Check_Search = HOL +\n  theories Vow_Certificate\n' > "$check/ROOT"
./vow explore examples/archive/history.vow --all-inputs --budget 1000 --proof > "$check/Vow_Certificate.thy"
isabelle build -j 1 -o threads=2 -D "$check"
```

[Countdown.thy](proofs/Countdown.thy) verifies the offset inequalities, termination and the bound for any finite list of independent cases. It assumes the exported costs cover each concrete step and a stopped case maps to a row with no moves. The same argument can discharge `AF(finished)`. For one case, `EF` and `AG` over Boolean combinations of current observations only need the reachable observations, including deadlocks. A repeatable concrete cycle can disprove eventual completion directly.

For one case, `AG(EF(finished))` asks whether a way to finish remains available at every reachable state. A worker can still postpone it forever. Start with finished groups. Add a group if every representative has at least one move into a group already accepted. If this reaches every group, completion stays possible. To find a counterexample, allow even one representative to supply a move. A group left out of that larger set has no path to completion. The [recovery lemmas](proofs/Refinement.thy) prove the two implications under the coverage assumption. Other nested queries may still need a stable graph. See [Principles of Model Checking](https://mitpress.ublish.com/book/principles-model-checking) for the distinction between reachability and branching time.

When neither approach succeeds within `--budget`, the compiler returns `V403` and no certificate. Restricting ports to fixed offers narrows the claim. These checks say nothing about wall-clock delivery.

### Completion for every finite pool

[Population](modules/kernel/src/main/scala/vow/Population.scala) first checks one fresh case. Every accepted step of a larger pool is also a step of the affected case alone. It lowers that case's rank and preserves the others. If the initial rank is `b`, a fixed population of `N` fresh cases can take at most `N * b` accepted steps. Progress needs a separate argument because shared capacity can block a step.

If each case holding a resource has a move that increases no resource count, at least one such case can advance. With nothing held, any accepted move of an unfinished case fits. [Population.thy](proofs/Population.thy) proves the resulting bound and completion theorem for arbitrary finite lists of cases. To check a specific table, run the following commands.

```sh
set -e
check=$(mktemp -d)
cp proofs/Flow.thy proofs/Population.thy "$check/"
printf 'session Check_Pool = HOL +\n  theories Vow_Population\n' > "$check/ROOT"
./vow explore examples/studio/batch.vow --any-cases --proof > "$check/Vow_Population.thy"
isabelle build -j 1 -o threads=2 -D "$check"
```

If a holder must acquire another resource, the compiler searches larger pools. Consider the end of a stuck run. At least one case holds a resource, since otherwise the one-case progress check would apply. Delete every case holding nothing at the end, including all its earlier steps. Lower usage cannot block a retained step, and the final usage is unchanged. Every retained case is unfinished and still blocked. There can be at most as many such cases as the sum of all capacities.

The checker tries populations through that limit under one budget. It reports an actual blocking history if it finds one. Exhausting the budget leaves the result unresolved. Arbitrary temporal queries still require a fixed population.

For this second method, `--proof` exports the reachable lists of holders. [Cutoff.thy](proofs/Cutoff.thy) checks that the empty list occurs, every allowed change or insertion preserves the list invariant, and each nonempty list permits progress. It then proves the completion bound for any finite pool. The proof checks closure independently of the size limit used to discover those lists.

Try the [appointment flow](examples/appointments/room.vow). A waiting patient holds a room and needs a nurse before the room can be released.

```sh
set -e
check=$(mktemp -d)
cp proofs/Flow.thy proofs/Population.thy proofs/Cutoff.thy "$check/"
printf 'session Check_Visits = HOL +\n  theories Vow_Population\n' > "$check/ROOT"
./vow explore examples/appointments/room.vow --all-inputs --any-cases --proof > "$check/Vow_Population.thy"
isabelle build -j 1 -o threads=2 -D "$check"
```

### Comparing two flows

[FlowCompare](modules/kernel/src/main/scala/vow/FlowCompare.scala) first checks shared resource names, limits and holder states, then matches public contracts and open ports. With `--all-inputs` it expands both flows together before matching input sets. It matches values by their external names, so changing the order of offers does not change key identities. A protected participant must retain its source digest.

The queue begins with two fresh cases. For every offer the comparison checks both results. A refusal must have the same reason. An acceptance must produce the same ordered work, completion flag, shared resource usage and records for participants with commitments. The pair of resulting states enters the queue once, even if several histories reach it. Each test consumes the larger delivery count of the two steps. The first difference includes its input path. Running out of budget leaves the comparison unresolved.

The `related_flow_replays` lemma in [Decision_Coverage.thy](proofs/Decision_Coverage.thy) explains why this suffices for arbitrary finite histories. If each offered step from a related pair preserves the relation and gives the same answer, replaying any sequence of offers preserves every answer. A repeated pair can be skipped. Both versions could have the same cycle or deadlock. Use `explore` separately for progress. Use [`upgrade`](FLOWS.md#change-the-participants-in-a-live-case) to check a particular log, including delivery acknowledgements and scheduled work.

### Check a specific flow

A claim such as "at most three accepted events" depends on every reachable configuration. Ask the compiler to export the graph and its ranks, then check them with Isabelle2025-2. Run this from an extracted bundle. Use `./target/vow` in a source checkout.

```sh
set -e
check=$(mktemp -d)
cp proofs/Flow.thy "$check/"
printf 'session Vow_Demo = HOL +\n  theories Vow_Certificate\n' > "$check/ROOT"
./vow explore examples/checkout/shop.vow --proof > "$check/Vow_Certificate.thy"
isabelle build -j 1 -o threads=2 -D "$check"
```

The first row describes a fresh case. Each row gives the rank, the finish flag and a list of zero-based successor indices. Isabelle checks that successors exist, every edge lowers the rank and exactly the finished rows have no successors. The resulting theorems rule out infinite paths in this table and bound every maximal path from row zero. In the example, changing the first rank from 3 to 1 makes the proof fail.

The source digest identifies the flow and its participants. Regenerate the theory from the sources under review and compare the files before relying on a saved certificate. Isabelle reasons about the exported table. It cannot detect an omitted source transition or authenticate the digest. The certificate excludes elapsed time, rejected inputs and the behavior of outside systems.

Only successful, complete explorations emit theories. Include `--all-inputs` for a flow with `accept` ports. A sampled graph alone gets `V408` and status 3. Large graphs can take substantially longer to check in Isabelle than to explore.

### Verify a temporal query

[Reachable](modules/kernel/src/main/scala/vow/Reachable.scala) starts from a fixed number of fresh cases. Each edge represents one accepted external input and all the internal work it causes. The model omits moves that would exceed shared capacity. A step that violates a local safety rule fails the analysis. Each attempt costs the delivery count and one additional unit for each other case. Budget exhaustion gives status 3.

[Temporal](modules/kernel/src/main/scala/vow/Temporal.scala) checks [branching-time properties](FLOWS.md#read-the-query) using [computation tree logic](https://www.cs.cmu.edu/~fp/courses/15816-s10/lectures/18-modck.pdf). It computes the configurations satisfying each subformula. To check a strong until, start with the goal configurations. Add a predecessor satisfying the guard when one successor qualifies for `EU`, or all successors qualify for `AU`. Continue until the set stops growing. A cycle that can avoid the goal prevents universal progress. There is no cutoff on path length.

The query requires a closed graph. Its work estimate is the number of vertices plus edges, multiplied by the number of terms after expanding the operators. A separate allowance of `--budget` covers this estimate. Split queries longer than 4096 characters or with more than 96 opening parentheses and negations combined.

[Temporal.thy](proofs/Temporal.thy) defines the meaning of strong until as a least fixed point. Its independent evaluator scans the whole table until stable. The `checked_sound` theorem proves that any returned set equals the semantics of the formula. The generated theory makes Isabelle recompute that set, compare it with the compiler's answer and prove membership of the initial configuration.

```sh
set -e
check=$(mktemp -d)
cp proofs/Temporal.thy "$check/"
printf 'session Query_Check = HOL +\n  theories Vow_Temporal\n' > "$check/ROOT"
./vow verify examples/checkout/shop.vow 'AF(finished)' --proof > "$check/Vow_Temporal.thy"
isabelle build -j 1 -o threads=2 -D "$check"
```

The theory includes the source digest, case count, successor lists, state labels and normalized formula. Review these inputs. The proof covers the exported model and formula, including cycles. It assumes the source was translated correctly and does not establish that the environment supplies any particular receipt.

### Host commits

The retry theorem only checks that reusing a token leaves state and queued work unchanged. A host must also retain the accepted input to distinguish a retry from conflicting use of the same token.

The [generated flow](FLOWS.md#embed-a-flow-in-your-application) evaluates one case. Suppose a room has four seats and three are occupied, including one seat held by the current case. That case can change its reservation to two seats. The new total is `3 - 1 + 2 = 4`. Two cases making that change from the same observation could overbook the room.

[Host.thy](proofs/Host.thy) proves that subtracting the old contribution and adding the new one gives the same total as replacing the case in the whole population. For a valid population and a checked graph edge, `guarded_commit` shows that checking each resource this way accepts exactly the moves permitted by the population model. It assumes the totals are current at commit, every affected resource is covered and no other case changes within that logical step. The [coordination avoidance paper](https://www.vldb.org/pvldb/vol8/p185-bailis.pdf) studies when concurrent changes can preserve an invariant without coordinating.

The publication lemmas model a single atomic update of state, accepted command identities and ordered work. A stale proposal changes nothing. Repeating an accepted identity adds no work while the identity is retained. The model covers the committed state, leaving authentication, conflict diagnostics and delivery to the host. The migration lemma preserves resource totals if each translated case contributes the same quantities.

The [generated tests](modules/kernel/src/main/scala/vow/FlowChecks.scala) compare the Scala flow against sampled interpreter transitions. Neither these tests nor the lemmas prove that an arbitrary application implements the protocol or that generated flow code matches every interpreter execution. Exercise the host with real races and recovery tests.

### Cutover and journal handoff

[Cutover.thy](proofs/Cutover.thy) checks three arguments. Given a relation closed under every offered step, `unique_snapshot` shows that a unique destination agrees with replay. The relation must include all reachable pairs. For each resource, `checked_recount` accepts exactly those streams whose contributions fit the new limit. The caller must supply each active case exactly once. Finally, `handoff_order` relates sequential requests to their ordered concatenation, and `rejected_handoff_no_publication` shows that a refusal in the handoff publishes neither an updated journal nor downstream work.

These lemmas cover the model. The generated converter, port bindings, history supplied by the host and transaction implementation need independent checks.

### Conditional storage writes

The [worker](examples/workers/transaction.mjs) lets the host choose the store. In [Flow.thy](proofs/Flow.thy), `conditional_writes_serialize` models proposals in the order the store decides them. Each successful write consumes one version and installs a new one. The winners have distinct versions. Replaying their events in order yields the same final state and work list. A stale proposal contributes no work.

This argument assumes an atomic comparison against a snapshot, a fresh version at every commit and faithful execution of the transition. A replicated store must retain those properties through failover. For instance, [etcd describes the guarantees of its key-value operations and what a timeout means](https://etcd.io/docs/v3.7/learning/api_guarantees/). A gateway must preserve them when mapping versions to HTTP tags. A lost response can leave the worker unsure of the outcome. The [network and retry tests](examples/workers/transaction.test.mjs) exercise conflicts and recovery. No theorem here guarantees that a remote recipient processes a request only once.

## Evidence and limits

- [Arithmetic.thy](proofs/Arithmetic.thy) proves that for two nonnegative integer ranges, checking all four endpoint combinations suffices to bound addition, subtraction and multiplication throughout both ranges. It also proves that the intermediate result for nonnegative 32-bit operands fits a signed 64-bit integer. This covers the arithmetic behind calculated migration fields. A calculation can still fail its declared target range.
- [Representatives.thy](proofs/Representatives.thy) proves that ranking a finite set of natural numbers within a gap fits the chosen prefix and preserves order and equality. The lemmas `choice_rows_exact`, `choice_rows_size` and `choice_widening` establish that the product contains exactly the well-typed rows, its size is the product of the lengths, and extending each set of names retains all old rows. Its agreement theorem requires both evaluators to commute with a shared encoding that distinguishes the two results.
- [Decision_Coverage.thy](proofs/Decision_Coverage.thy) proves general facts about coverage, disjointness and what can be recovered when a migration merges cases. Its `migrate_replay` theorem shows that if translating a single step preserves its next state and answer for every state and event, the same holds for the final state and ordered answers of any finite replay.
- [RepresentativeTest](modules/kernel/src/test/scala/vow/RepresentativeTest.scala) compares ordering profiles against exhaustive enumeration on small domains. [ChangeTest](modules/driver/src/test/scala/vow/driver/ChangeTest.scala) exercises 220 edits, including removed work, omitted guards and harmless reordering.
- [TargetTest](modules/driver/src/test/scala/vow/driver/TargetTest.scala) compiles generated modules and checks the public Scala API. CI runs the same test applications on the JVM and with Scala Native, checking both outputs against the same expected results.

Isabelle checks the exported decisions and tables under the assumptions above. There is no end-to-end theorem from source bytes to native execution. A checked build certifies the declared local rules within this edition's semantics. When embedding a generated decision, the host controls identity, transaction boundaries, delivery, authorization, retries and recovery. The [local case runtime](FLOWS.md#what-survives-failure) handles storage and pending work for a single case or a shared pool.
