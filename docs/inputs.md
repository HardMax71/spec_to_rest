# Which inputs can a flow distinguish?

Suppose the shop and bank both know order A, but the warehouse has order B. A receipt for A matches only two of the three records. The checker must preserve that difference even when it replaces real order numbers with sample values.

Time has a similar constraint. If two readings are one millisecond apart, the checker cannot invent a third reading strictly between them.

For command examples, start with [open input ports](flows.md#check-every-admitted-input). This page explains the analysis behind `--all-inputs`.

## Covering open inputs

The [input analysis](../modules/kernel/src/main/scala/vow/InputDomain.scala) retains every fixed offer and adds representative events on `accept` ports. A safe choice for one decision could miss a later interaction. For example, an event may need to differ from both an ID saved by the first participant and an ID saved by the last.

For keys, keep all labels in the offers. For each participant, count the most key fields it can retain in a single state. Add those counts and the largest number of key fields in any one external event. Reserve that many more names.

A new event can match any live name or choose a fresh one for each distinct new value. The [extension lemma](../proofs/Representatives.thy) proves that a finite supply of that size suffices to extend an injection while preserving existing assignments.

A linked message can only copy a key it received or already held. A settled step has no internal messages left, so names absent from the saved states and offers can be reused. Equality and inequality survive this renaming. Participants in separate cases only share capacity, which depends on state names.

A comparison uses one supply large enough to keep both versions' records distinct. This reasoning covers the observations made by the flow commands. It would need revisiting if the language added key ordering, identity generation or cross-case lookups.

Other field types need different treatment.

- For choices, optional values and bounded sequences, try every allowed value.
- For numbers, split each range at constants and fixed offers. If the rules use only equality and comparisons to constants, use the count of live and incoming fields to bound the samples needed in each gap.
- If the flow calculates with stored numbers or compares their order across fields, keep the full range for that numeric type.

Before generating events, the compiler checks how many combinations of fields it would need.

## Ordered timestamps across events

Input refinement and final exploration each get a separate `--budget`. Each refinement pass uses part of the same allowance.

Suppose an appointment starts after admission. The rule `now >= at` always permits a start. With `now > at`, admitting someone at `9223372036854775807ms` leaves no legal start time. A few small timestamps would give the wrong explanation for this deadlock.

For equality alone, timestamps work like keys. For order within one event, ranks suffice. When a later event can compare a new time with a saved one, [Timeline](../modules/kernel/src/main/scala/vow/Timeline.scala) keeps every fixed offer time and divides the range at those points. It shortens long intervals while tracking how many milliseconds are available before, between and after saved times.

1. Choose a precision `d`, starting at zero. Keep the order and equalities of the saved times. Count each gap up to `d`. These data, the participant records and all other field values form the state profile.
2. An event with at most `m` timestamps can split one gap into at most `m + 1` gaps. Count the original gap up to `k = m + (m + 1) * d` to cover every possible split at precision `d`. The [relocation theorem](../proofs/Representatives.thy) shows how to move a split between two intervals that agree up to `k`. Any spare ticks fit in a gap already at its cap.
3. For at most `s` saved times, keep up to `s + (s + 1) * k` ticks per interval. In a shortened interval at least one gap reaches `k`. If `a` gaps reached `d`, the number of possible refinements there is `(k - d + 1)^a - (k - d)^a`. The checker requires all of them for every reachable profile. A version comparison tracks both records on the same timeline.
4. For exploration and temporal queries, group states by participant state names. Split groups until members can reach the same set of groups in one step. All representatives of one profile must stay together. If a check fails, try finer gaps while budget remains.

[Refinement.thy](../proofs/Refinement.thy) proves that matching observations and successor groups preserve temporal formulas, including strong until. The proof assumes coverage and stability. The Scala implementation that establishes these conditions remains part of the trusted code. A witness places omitted ticks back in a long gap, so its event times can be replayed.

## Count long runs without expanding them

In the [archive search](../examples/archive/Lookup.vow), each accepted page moves a cursor strictly backward. A timestamp can decrease once per millisecond. Distinguishing every possible path length would take more than nine quintillion states.

[Countdown](../modules/kernel/src/main/scala/vow/Countdown.scala) uses the [size-change principle](https://www.ccs.neu.edu/home/pete/courses/Formal-methods/2008-Fall/readings/lee01sizechange.pdf). After the gap coverage check succeeds, the checker tries the earliest and latest saved instants and their distances to the upper endpoint. A state with no saved timestamp contributes zero. The rank adds a nonnegative offset shared by every representative of the same profile.

In the simplest case, a strict decrease costs zero, a nonincrease costs one, and an arbitrary change costs `2^63`. The old offset must cover the new offset plus the cost.

### When the search changes direction

A search can scan backward to find an entry, then scan forward to collect its history. No single clock direction explains both loops. The checker groups profiles that can reach each other and picks a clock for each group, starting with groups that have no exits. The first loop can use the cursor itself and the second can use its distance to the largest timestamp.

Crossing to a different clock costs the full `2^63` when the destination holds a time. If the search can switch back, the two loops must pass together with a single clock. The exported proof lists the chosen clock for every row.

Some processes alternate a decrease with a review that leaves the cursor alone. For these the checker also tries a larger weight `w` equal to the number of profiles. The rank becomes `offset + w * tick`. For an edge of cost `c`, the old offset must cover the new offset plus `1 + (c - 1) * w`.

A single decrease can then account for several review steps. The checker propagates bounds backward and accepts only a fixed point. Progress also requires a move from every unfinished representative. For independent cases, add their ranks.

### Check the countdown proof

```sh
set -e
check=$(mktemp -d)
cp proofs/Flow.thy proofs/Countdown.thy "$check/"
printf 'session Check_Search = HOL +\n  theories Vow_Certificate\n' > "$check/ROOT"
./vow explore examples/archive/history.vow --all-inputs --budget 1000 --proof > "$check/Vow_Certificate.thy"
isabelle build -j 1 -o threads=2 -D "$check"
```

[Countdown.thy](../proofs/Countdown.thy) verifies the offset inequalities, termination and the bound for any finite list of independent cases. It assumes the exported costs cover each concrete step and a stopped case maps to a row with no moves. The same argument can discharge `AF(finished)`. For one case, `EF` and `AG` over Boolean combinations of current observations only need the reachable observations, including deadlocks. A repeatable concrete cycle can disprove eventual completion directly.

### Can the case still recover?

For one case, `AG(EF(finished))` asks whether a way to finish remains available at every reachable state. A worker can still postpone it forever.

Start with finished groups. Add a group if every representative has at least one move into a group already accepted. If this reaches every group, completion stays possible. To find a counterexample, allow even one representative to supply a move. A group left out of that larger set has no path to completion.

The [recovery lemmas](../proofs/Refinement.thy) prove the two implications under the coverage assumption. Other nested queries may still need a stable graph. For the distinction between reachability and branching time, see [these CTL lecture notes](https://www.cs.cmu.edu/~fp/courses/15816-s10/lectures/18-modck.pdf) or Baier and Katoen's *Principles of Model Checking* (MIT Press, 2008, ISBN 9780262026499).

When neither approach succeeds within `--budget`, the compiler returns `V403` and no certificate. Restricting ports to fixed offers narrows the claim. These checks say nothing about wall-clock delivery.
