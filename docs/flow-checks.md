# How flow completion is checked

The [checkout example](flows.md#check-both-orders-of-arrival) finishes within three accepted events. The order opens, then payment and stock confirmations arrive in either order. To prove that bound, the checker asks two questions.

1. Can every unfinished case take another step? This rules out a deadlock.
2. Does each accepted step reduce the number of steps left in the longest possible run? This rules out an endless loop.

The check assumes an available step eventually happens. A real bank can leave the shop waiting.

## Flows

[Flow](../modules/kernel/src/main/scala/vow/Flow.scala) routes internal messages in order. [Explore](../modules/kernel/src/main/scala/vow/Explore.scala) checks the reachable combinations of participant states starting from fresh cases. The graph records a path to each discovery. Rejected external events do not change the configuration. The search stops on an internal failure or forbidden result. Every unfinished configuration needs an accepted successor.

A **rank** bounds how many steps can remain. Completed configurations get rank zero. A predecessor gets one plus the maximum successor rank once all its successors have ranks. If a configuration still lacks a rank, following unranked successors eventually repeats a configuration in the finite graph. The report shows a path and a repeatable cycle.

[Flow.thy](../proofs/Flow.thy) proves that a decreasing natural rank bounds every path and precludes an infinite execution. Together with progress, it implies maximal runs end in a finish state. A separate lemma describes rollback when a suffix of a batch fails. These results assume the stated transition relation and rank conditions. They do not prove the graph construction, filesystem or adapter implementation. [Flow scope and runtime assumptions](flows.md#reading-exploration-results)

For a closed flow the graph includes the fixed offers. For open ports, [input analysis](inputs.md) can cover all admitted values. Use `--all-inputs` to request that scope.

## Check a specific flow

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

## Completion for every finite pool

[Population](../modules/kernel/src/main/scala/vow/Population.scala) first checks one fresh case. Every accepted step of a larger pool is also a step of the affected case alone. It lowers that case's rank and preserves the others. If the initial rank is `b`, a fixed population of `N` fresh cases can take at most `N * b` accepted steps. Progress needs a separate argument because shared capacity can block a step.

If each case holding a resource has a move that increases no resource count, at least one such case can advance. With nothing held, any accepted move of an unfinished case fits. [Population.thy](../proofs/Population.thy) proves the resulting bound and completion theorem for arbitrary finite lists of cases. To check a specific table, run the following commands.

```sh
set -e
check=$(mktemp -d)
cp proofs/Flow.thy proofs/Population.thy "$check/"
printf 'session Check_Pool = HOL +\n  theories Vow_Population\n' > "$check/ROOT"
./vow explore examples/studio/batch.vow --any-cases --proof > "$check/Vow_Population.thy"
isabelle build -j 1 -o threads=2 -D "$check"
```

### When one resource is not enough

If a holder must acquire another resource, the compiler searches larger pools. Consider the end of a stuck run. At least one case holds a resource, since otherwise the one-case progress check would apply.

Delete every case holding nothing at the end, including all its earlier steps. Lower usage cannot block a retained step, and the final usage is unchanged. Every retained case is unfinished and still blocked. There can be at most as many such cases as the sum of all capacities.

The checker tries populations through that limit under one budget. It reports an actual blocking history if it finds one. Exhausting the budget leaves the result unresolved. Arbitrary temporal queries still require a fixed population.

For this second method, `--proof` exports the reachable lists of holders. [Cutoff.thy](../proofs/Cutoff.thy) checks that the empty list occurs, every allowed change or insertion preserves the list invariant, and each nonempty list permits progress. It then proves the completion bound for any finite pool. The proof checks closure independently of the size limit used to discover those lists.

Try the [appointment flow](../examples/appointments/room.vow). A waiting patient holds a room and needs a nurse before the room can be released.

```sh
set -e
check=$(mktemp -d)
cp proofs/Flow.thy proofs/Population.thy proofs/Cutoff.thy "$check/"
printf 'session Check_Visits = HOL +\n  theories Vow_Population\n' > "$check/ROOT"
./vow explore examples/appointments/room.vow --all-inputs --any-cases --proof > "$check/Vow_Population.thy"
isabelle build -j 1 -o threads=2 -D "$check"
```

## Verify a temporal query

[Reachable](../modules/kernel/src/main/scala/vow/Reachable.scala) starts from a fixed number of fresh cases. Each edge represents one accepted external input and all the internal work it causes. The model omits moves that would exceed shared capacity. A step that violates a local safety rule fails the analysis. Each attempt costs the delivery count and one additional unit for each other case. An unfinished analysis gives status 3.

[Temporal](../modules/kernel/src/main/scala/vow/Temporal.scala) checks [branching-time properties](flows.md#read-the-query) using [computation tree logic](https://www.cs.cmu.edu/~fp/courses/15816-s10/lectures/18-modck.pdf). It computes the configurations satisfying each subformula. To check a strong until, start with the goal configurations. Add a predecessor satisfying the guard when one successor qualifies for `EU`, or all successors qualify for `AU`. Continue until the set stops growing. A cycle that can avoid the goal prevents universal progress. There is no cutoff on path length.

The query requires a closed graph. The branching-time checker estimates work using the number of vertices plus edges, multiplied by the number of terms after expanding the operators. A separate allowance of `--budget` covers this estimate. Split queries longer than 4096 characters or with more than 96 opening parentheses and negations combined.

### When TLC runs

For a property with one [temporal operator](flows.md#read-the-query), the driver sends a [TLA+ model](../modules/kernel/src/main/scala/vow/Tla.scala) to [TLC](CONTRIBUTING.md#verification-tools). This covers `AX`, `EX`, `AF`, `EF`, `AG`, `EG`, `AU` and `EU`, including a negated query. The same applies to properties declared inside a flow.

A nested question such as `AG(EF(finished))` asks whether there is still a way to finish from **each** reachable configuration. The branching-time checker answers that directly. In a development checkout it can also handle queries when TLC is absent. Some clock models use a separate [time argument](inputs.md).

The model starts each case at the first state of a single-case graph. A step advances one case and checks the combined capacity limits. Even a retry that returns to the same state changes a Boolean marker. This lets TLC distinguish the retry from arbitrarily waiting without an event. If no move is possible the state repeats forever. The model requires progress while moves exist, without requiring any particular case or event to get a turn.

For `AF(finished)`, TLC looks for a path that can avoid completion forever. For `EF(finished)`, it looks for a counterexample to the claim that completion is unreachable. The [monitor proofs](../proofs/Monitor.thy) cover the next-step and strong-until tests and how to interpret these results. The model translation and TLC itself are trusted.

TLC can explore large case combinations without constructing the full product in Scala first. For smaller graphs, traces and certificates, the driver checks the two answers for agreement. Disagreement, timeout or incomplete solver output leaves the query inconclusive. A successful `--proof` still needs the complete local certificate.

### How the local checker checks its answer

Consider a retry that can return to the same state forever. Following the retry back to itself cannot justify a claim that the process must finish. The search assigns a distance to each state it believes can reach the goal. The [exported checker](../proofs/Ranked_Temporal.thy) verifies the distances on every edge.

For an existential query, at least one successor needs a smaller distance. For a universal query, all successors do. The checker also examines every excluded state to catch paths the search missed. Isabelle proves that these two checks recover the exact set of states that satisfy strong until on the supplied graph. The graph and the labels assigned to its states still need independent review.

### Check the temporal certificate

[Temporal.thy](../proofs/Temporal.thy) defines the meaning of strong until as a least fixed point. Its independent evaluator scans the whole table until stable. The `checked_sound` theorem proves that any returned set equals the semantics of the formula. The generated theory makes Isabelle recompute that set, compare it with the compiler's answer and prove membership of the initial configuration.

```sh
set -e
check=$(mktemp -d)
cp proofs/Temporal.thy "$check/"
printf 'session Query_Check = HOL +\n  theories Vow_Temporal\n' > "$check/ROOT"
./vow verify examples/checkout/shop.vow 'AF(finished)' --proof > "$check/Vow_Temporal.thy"
isabelle build -j 1 -o threads=2 -D "$check"
```

The theory includes the source digest, case count, successor lists, state labels and normalized formula. Review these inputs. The proof covers the exported model and formula, including cycles. It assumes the source was translated correctly and does not establish that the environment supplies any particular receipt.
