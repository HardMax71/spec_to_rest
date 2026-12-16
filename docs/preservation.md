# What survives an upgrade?

Suppose a library adds renewals. A test of one reader's return can tell you whether that loan converts correctly. To know what happens to every existing loan, you need a wider check.

| Check | What it covers |
| --- | --- |
| Process migration | All records that fit the old types, including old states the current rules can no longer reach. |
| Flow comparison | Pairs of states the two flows reach from the same inputs, within the selected scope. |
| Local `upgrade` | One saved history replayed under the new rules. |

[Choose a command](migrations.md) for the change you want to make.

## Comparing releases

[The comparison](../modules/kernel/src/main/scala/vow/Compare.scala) first checks module and process identity, the key, type definitions, imported type aliases, declaring ports, constructor names, field names, types and order. Without a migration file, a schema difference stops the comparison with `V303`. Renumbering a module version alone leaves behavior unchanged.

When the formats match, the compiler compares both decisions on the same sample inputs. If both versions use the same default refusal for a state and event, there is no need to test every value on that route.

Breaking an old expectation fails the comparison, even if the new version removed it. Changing the list of expectations without breaking an old one still calls for review. The report names the state and event and points to the line in each version. Changing a condition can appear as a removal and an addition. Moving the same expectation to a different line has no effect.

The report groups examples by state, event and whether a previous expectation failed. A breadth-first search of the old version looks for a short sequence that leads to the example.

**Hypothetical** means the search found no such sequence among its samples. The state may still be reachable. The decision comparison covers every state the types allow, including unfinished work.

This command cannot decide whether a change is authorized, recover a missing receipt, establish global inventory safety or prove that an external worker eventually acts. It reads no production database. Compare a proposed release separately against real cases and independently authored obligations.

## Checking a migration

A valid mapping must account for every old state, event and pending request. [The validator](../modules/kernel/src/main/scala/vow/Migration.scala) checks field types, ranges and choice membership, keeps every old field and prevents two alternatives from sharing a destination. These restrictions let you recover the original typed value from its translation. They cannot establish that the business meaning of a renamed field or a default is correct.

For each old state and event, including the start of a new case, the compiler compares two paths.

1. Run the old decision, then translate its result. A rejection keeps its reason. A commit translates the next state and every request in order.
2. Translate the old state and event first, then run the new decision.

Both paths must agree. For example, an old return cannot put book B12 back on the shelf if its translated event would restock B13.

### What the mapping must keep

[Commitment comparison](../modules/kernel/src/main/scala/vow/CommitmentChange.scala) checks the source events and traces the protected fields through the mapping. It compares field positions symbolically, so two terms of the same type cannot be swapped even if a particular sample gives them equal values. Imported events retain their declaring port through local aliases. The [commitment tests](../modules/driver/src/test/scala/vow/driver/CommitmentTest.scala) include a coordinated swap of all inputs and saved fields, a changed receipt source and a deleted declaration.

The same comparison checks the clock source, exact boundary, timestamp fields and the meaning of each mapped state. Mapping `DeliveredLate` to `Delivered` would change history even if both states rejected all future events. The [deadline tests](../modules/driver/src/test/scala/vow/driver/DeadlineTest.scala) cover that case and swaps of same-typed timestamps.

For a partially fulfilled order, the comparison traces the original quantity and remaining balance independently through every open, fulfilled, released and compensated state. It checks each evidence source, the cancellation state restriction and the compensation identity. Renaming a saved state is safe when all these roles and the decisions survive. Swapping the two quantities in a closed record fails even when that record rejects every future event.

For a journal, the comparison also checks the ID type, duty, source identities and adjustment authorities. Each adjustable field in a pending state must map to exactly one field. The converter replays the supplied book and checks every translated state and request list. The [printing example](../examples/printing/PrintDemo.scala) corrects a report after upgrading. A host must still preserve the original event log and delivery records.

### Read the result

A successful migration preserves the decisions on both paths and every existing commitment. `PASS` means the checker found no additional changes to review. `REVIEW` asks you to check changes such as a renamed request or a revised expectation. A broken guarantee produces `ERROR` and blocks generation. For a changed decision, the report shows the original input, its translation, and the expected and actual decisions.

For choices, each old member must still exist by name. The generated converter matches each old Scala case explicitly. The [choice tests](../modules/driver/src/test/scala/vow/driver/ChoiceTest.scala) cover reordering, widening, removed members, invalid defaults and old decisions that change after widening.

The search includes old inputs newly handled by the candidate, even if they previously fell through to the default. It partitions the old ranges at constants from the mapping too. For instance, an added field initialized to 52 can make a new guard distinguish an old value of 52 even if neither program contains that literal. When both sides use the same default, the result follows directly without enumerating the route.

The handler guarantee applies to sequences of old events starting in any translated old state. For journal commands, verification covers the adjustment rules described above, named histories and the checks during conversion of a specific book. New events, newly admitted values and cases reached through those operations require their own expectations. The compiler does not inspect stored bytes, change a database or check how a downstream service interprets a request.

The [migration tests](../modules/driver/src/test/scala/vow/driver/MigrationTest.scala) exercise these checks. [LoanDemo](../examples/loans/LoanDemo.scala) tests the generated converter on concrete records.

[Decision_Coverage.thy](../proofs/Decision_Coverage.thy) covers disjointness and the information lost when a migration merges cases. Its `migrate_replay` theorem shows that if translating a single step preserves its next state and answer for every state and event, the same holds for the final state and ordered answers of any finite replay.

## Comparing two flows

[FlowCompare](../modules/kernel/src/main/scala/vow/FlowCompare.scala) first checks shared resource names, limits and holder states, then matches public contracts and open ports. With `--all-inputs` it expands both flows together before matching input sets. It matches values by their external names, so changing the order of offers does not change key identities. For a protected participant the comparison checks its tokens and those of its imports. Changes to whitespace or comments still change the source hash used to reopen a saved log.

The queue begins with two fresh cases. For every offer the comparison checks both results. A refusal must have the same reason. An acceptance must produce the same ordered work, completion flag, shared resource usage and records for participants with commitments.

The pair of resulting states enters the queue once, even if several histories reach it. Each test consumes the larger delivery count of the two steps. The first difference includes its input path. Running out of budget leaves the comparison unresolved.

The `related_flow_replays` lemma in [Decision_Coverage.thy](../proofs/Decision_Coverage.thy) explains why this suffices for arbitrary finite histories. If each offered step from a related pair preserves the relation and gives the same answer, replaying any sequence of offers preserves every answer. A repeated pair can be skipped. Both versions could have the same cycle or deadlock. Use `explore` separately for progress. Use [`upgrade`](workers.md#change-the-participants-in-a-live-case) to check a particular log, including delivery acknowledgements and scheduled work.

## Host commits

A retry must leave state and queued work unchanged. Keep the accepted input so the application can distinguish a retry from a new command reusing the same ID.

The [generated flow](host.md) evaluates one case. Suppose a room has four seats and three are occupied, including one seat held by the current case. That case can change its reservation to two seats. The new total is `3 - 1 + 2 = 4`. Two cases making that change from the same observation could overbook the room.

[Host.thy](../proofs/Host.thy) proves that subtracting the old contribution and adding the new one gives the same total as replacing the case in the whole population. For a valid population and a checked graph edge, `guarded_commit` shows that checking each resource this way accepts exactly the moves permitted by the population model. It assumes the totals are current at commit, every affected resource is covered and no other case changes within that logical step.

The [coordination avoidance paper](https://www.vldb.org/pvldb/vol8/p185-bailis.pdf) studies when concurrent changes can preserve an invariant without coordinating.

The publication lemmas model a single atomic update of state, accepted command identities and ordered work. A stale proposal changes nothing. Repeating an accepted identity adds no work while the identity is retained. The model covers the committed state, leaving authentication, conflict diagnostics and delivery to the host. The migration lemma preserves resource totals if each translated case contributes the same quantities.

The [generated tests](../modules/kernel/src/main/scala/vow/FlowChecks.scala) compare the Scala flow against sampled interpreter transitions. Neither these tests nor the lemmas prove that an arbitrary application implements the protocol or that generated flow code matches every interpreter execution. Exercise the host with real races and recovery tests.

## Cutover and journal handoff

[Cutover.thy](../proofs/Cutover.thy) checks three arguments. Given a relation closed under every offered step, `unique_snapshot` shows that a unique destination agrees with replay. The relation must include all reachable pairs. For each resource, `checked_recount` accepts exactly those streams whose contributions fit the new limit. The caller must supply each active case exactly once. Finally, `handoff_order` relates sequential requests to their ordered concatenation, and `rejected_handoff_no_publication` shows that a refusal in the handoff publishes neither an updated journal nor downstream work.

These lemmas cover the model. The generated converter, port bindings, history supplied by the host and transaction implementation need independent checks.

## Conditional storage writes

The [worker](../examples/workers/transaction.mjs) lets the host choose the store. In [Flow.thy](../proofs/Flow.thy), `conditional_writes_serialize` models proposals in the order the store decides them. Each successful write consumes one version and installs a new one. The winners have distinct versions. Replaying their events in order yields the same final state and work list. A stale proposal contributes no work.

This argument assumes an atomic comparison against a snapshot, a fresh version at every commit and faithful execution of the transition. A replicated store must retain those properties through failover. For instance, [etcd describes the guarantees of its key-value operations and what a timeout means](https://etcd.io/docs/v3.7/learning/api_guarantees/). A gateway must preserve them when mapping versions to HTTP tags.

A lost response can leave the worker unsure of the outcome. The [network and retry tests](../examples/workers/transaction.test.mjs) exercise conflicts and recovery. No theorem here guarantees that a remote recipient processes a request only once.
