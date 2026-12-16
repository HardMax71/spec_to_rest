# Check generated code

The [refund walkthrough](scala.md) tests whether the generated program sends a refund at the limit to a manager. What if you need to check a branch that none of the tests reach?

Start with the generated tests. For a structural check of a specific build, export evidence and run Isabelle2025-2 on the build machine. Each check below answers a different question.

| Check | What to inspect |
| --- | --- |
| Generated tests | Compare complete results, including the order of requests, on selected inputs. |
| [Decision proof](#check-the-emitted-decision) | Compare the emitted Scala method with the handlers in a source snapshot. |
| [Inline expectations](#check-inline-expectations) | Check the selected action against each written requirement. |
| [Native selector proof](#check-native-branch-selection) | Check the bytes that choose a branch given evaluated guard results. |

## What runs inside the compiler

The parser supplies a process and the type checker supplies linked field layouts. [Isabelle](../proofs/Compiler.thy) exports the code that resolves the decision bindings, lowers each handler into ordered branches, renders the standalone method and compiles the optional selector. The checker uses the same exported rules for matching, fallback choices and arithmetic. [Rebuild the export](CONTRIBUTING.md#change-the-decision-compiler) after a theory change.

The [source adapter](../modules/kernel/src/main/scala/vow/DecisionSource.scala) passes the parsed process to that code. A second path builds the evidence from the source snapshot. Run Isabelle on that evidence to check a particular output file. The usual `build` command runs the exported functions without starting Isabelle.

## Checking generated code

The [test generator](../modules/kernel/src/main/scala/vow/ScalaChecks.scala) asks the reference evaluator for the expected decision on each input. It writes those answers into a separate Scala file.

- If the finite sample fits the budget, the suite keeps the full sample for regression tests.
- Larger suites use the [inputs found by Z3](decision-checks.md#symbolic-checks).
- If a state and event have neither a handler nor an expectation, only the declared default can apply. The suite tries one valid input per such pair, including events on a fresh case.

For processes with commitments, the generated suites also compare the outstanding duties read by `pending` on each saved input against those computed by the reference evaluator. Migration replays run the same check on converted states.

For a named history, the [generated checks](../modules/kernel/src/main/scala/vow/JournalChecks.scala) compare the decision and revision after each post, restore the accepted posts and compare the entries and credit index. Migration suites also check each translated post and the upgraded book. The simulator and generated decision share the journal rules. A mistake in those shared rules can affect both, so independently written expected outcomes matter.

The suite checks the source hash before running a case, including when a developer reused a version number. Migration suites also check the source hashes for both versions and the mapping. A converter refuses to use a target decision from a different source revision.

The test calls the public constructors and checks that they preserve the sampled values. It then calls the compiled `decide` function and compares the entire result, including the next state, the order and arguments of every outgoing request, and the rejection reason. A regression test deliberately swaps two requests in generated code and verifies that the suite reports the mismatch.

### Test an application adapter

Call `verifyWith` on a generated decision suite. Give it a function that accepts the saved state and event, runs your adapter in isolation and returns the observed decision. For example, a test of a message codec can encode the decision, decode what would be delivered and return that result.

```scala
import vow.generated.Shop.Returns.RefundDecision as Refund
import vow.generated.Shop.Returns.RefundDecisionChecks

def checkCodec(roundTrip: Refund.Decision => Refund.Decision): Unit =
  RefundDecisionChecks.verifyWith: (previous, input) =>
    roundTrip(Refund.decide(previous, input))
```

The suite compares the full answer, including every request and its position. A missing payment request fails the test even when the next state is correct. Use a test double or an isolated sandbox. Each call is an independent example and may start from a state that no live customer has reached. The callback replaces the decision call only. Commitment projections and journal replays still use the generated module. Test [host recovery and concurrent writes](host.md#test-a-host) separately.

### Migration tests

The [migration test generator](../modules/kernel/src/main/scala/vow/ScalaMigrationChecks.scala) records expected values with the reference evaluator before the converter is compiled. It exercises the converter in two ways.

- **Direct conversions** check two keys and every old state, event and request alternative. Start at the low bounds, zero milliseconds, one identity per key type and the first choice member. Vary one field at a time to cover high bounds, maximum timestamps, a second identity and remaining choices. Include distinct records from old inputs and outcomes. This can catch swapped fields in a request that no rule emits.
- **Decision replays** pass old states and events through the compiled converter, then call the new decision. The expected answer comes from running the old decision in the reference evaluator and translating its outcome there. Replay all comparison inputs and one input per skipped default pair. A failed conversion stops the run, so a failed state conversion cannot become a fresh case.

This comparison can catch mistakes in code generation that checking the source alone would miss. Both paths share the resolved program, so a mistake in resolution can affect both. Keep independently written examples and expectations. A passing run establishes agreement on the tested inputs. It cannot certify arbitrary edits to the target or recover an unstated business requirement.

## Check the emitted decision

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

The build writes a copy of the input and a [proof file](../modules/kernel/src/main/scala/vow/DecisionProof.scala) beside the Scala decision and tests. The `cmp` command checks the snapshot against the file you reviewed. Run Isabelle to check the proof. Regenerate the bundle after any edit, including changes to imports.

[Frontend.thy](../proofs/Frontend.thy) reads the process from `start` through `otherwise reject` and the closing brace. It compares the tokens with the exported syntax, ignoring whitespace and comments. Using the linked field layouts, it independently binds state and event fields, resolves aliases, puts arguments in declaration order and translates expressions and requests.

For a grouped handler, the reader reconstructs how mismatches and eligibility checks select each answer. It handles shared state patterns too.

- A separate theorem compares fixed declarations and local policy tokens with the snapshot. It also checks the generated Scala policy methods against the policy trees.
- The `source_schema` theorem checks field names, types and order against the source for every state and locally declared event or request. It checks that every state carries its fixed fields.
- The `public_schema` theorem checks that the Scala declarations match those layouts.

Imported channels are checked by their local import names. Their definitions, the linked type domains and the mapping of source names to Scala names remain trusted inputs.

[Observation.thy](../proofs/Observation.thy) proves a condition for a deterministic decision to exist. Every pair of histories that looks identical to the handler must require the same answer. The compiler looks for a counterexample in named examples when replay fails. The theorem covers the criterion. It does not certify the implementation of this search or the completeness of your examples.

[Decision.thy](../proofs/Decision.thy) defines two ways to choose a result. The first reads the handlers directly. The second runs a list of pattern matches, turning each `else` into an unguarded branch for the same state and event. Both skip expectations. The `lowering_correct` theorem proves that these give the same symbolic answer for every route and every assignment of truth values to the tests. The answer includes the next state and ordered requests, or the rejection reason.

Isabelle independently renders those matches, including guards, expressions and the default rejection. It reads the actual `decide` method in the adjacent Scala file and checks the lines for equality. Try changing `event.fee < 10` to `event.fee <= 10` in that file and running the last command again. The proof fails. A formatting change within the method can fail this exact comparison too.

You can also change `fee < 0.10` to `fee <= 0.10` in the snapshot. The source check fails even if the Scala file is untouched. The proof trusts the readers, linked declarations and type information, and the interpretation of Scala expressions. It does not check the import resolver, surrounding Scala declarations, journal, migration code or native toolchain. Keep the executable tests for those parts.

## Check inline expectations

A compiler can translate the wrong business rule perfectly. The [refund example](../examples/refunds.vow) requires review when the amount equals the limit. Changing `<` to `<=` in the handler would request payment without review. The ordinary check reports the conflict. You can also ask Isabelle to check the decision against the written requirement independently.

```sh
set -e
check=$(mktemp -d)
./vow build examples/refunds.vow --out "$check" --proof
cmp examples/refunds.vow "$check/Vow_RefundDecision.vowsrc"
cp proofs/Decision.thy proofs/Frontend.thy proofs/Native.thy proofs/Expectations.thy "$check/"
printf 'session Check_Refund = HOL +\n  theories Vow_RefundDecision_Expectations\n' > "$check/ROOT"
isabelle build -j 1 -o threads=2 -D "$check"
```

Only processes with inline expectations get an `_Expectations.thy` file. It checks the number of claims after expanding shared state patterns. For every claim, [Expectations.thy](../proofs/Expectations.thy) checks the selected symbolic action under the stated conditions. This includes the rejection code or the next state and all request expressions in order. An explicit `else` also has to hold when a condition fails.

The proof assumes that comparisons use a consistent ordering of values and that members of an enumeration are distinct. It can rule out `amount < limit` when `amount == limit`. It can also use a failed test to reason about the next branch.

The proof compares result expressions directly. A rule returning `x * 1` and an expectation returning `x` agree on every input. Proving that equality can still require extra algebra. In that case `build --proof` reports `INCONCLUSIVE V215` before writing any files.

You can still use the ordinary build and tests. The ordinary checker separately checks for conditions that can never hold.

Named examples and histories remain replay tests. A missing or mistaken requirement needs review by the people who own the business process.

## Check native branch selection

The optional [native selector](../modules/kernel/src/main/scala/vow/NativeDispatch.scala) chooses the first matching branch. For example, a packing fee below ten minor units goes to a different branch from a fee of exactly ten. The guard values and the order in which the branches are tested both matter.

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

The normal `decide` method stays portable. For the native path, `decideWith(previous, input)(select)` builds a byte array and calls a selector with the signature `uint32_t select(const uint8_t *facts)`. The exported symbol in this example is `vow_Warehouse_Packing_PackDecision_select`.

Each branch gets a route bit followed by one byte per guard. A mismatch leaves the row at zero. The first row containing only ones wins. The index after the last row selects the default rejection. The wrapper returns `None` for an invalid index or incompatible route.

[Native.thy](../proofs/Native.thy) checks the wrapper text against the same lowered handlers as the direct method. It checks the extracted bytes, proves their decoding unique within the modeled instruction sequences and proves that the selected action agrees with the source rules for every route and assignment of guard values. Flipping a byte in either `.bin` invalidates the proof. [TargetTest](../modules/driver/src/test/scala/vow/driver/TargetTest.scala) links the selector and runs both paths against the reference answers.

When both theories pass, `expected_selection` takes the selector theorem for the same rules and default rejection. For flags computed from the modeled comparisons, the index selects the action required by the inline expectation.

### What remains trusted

Each build supplies its own evidence. This is called translation validation. The [seL4 verification overview](https://sel4.net/Verification/proofs.html) explains why an executable needs a separate argument beyond the source proof. [Alive2](https://pldi21.sigplan.org/details/pldi-2021-papers/5/Alive2-Bounded-Translation-Validation-for-LLVM) checks bounded transformations of LLVM IR. [CakeML](https://www.cambridge.org/core/journals/journal-of-functional-programming/article/verified-cakeml-compiler-backend/E43ED3EA740D2DF970067F4E2BB9EF7D) illustrates the larger task of verifying a compiler backend.

Here the trusted boundary includes the instruction model, calling convention, memory containing the supplied facts, evaluation of guard expressions, construction of results and final linking. The theorem covers the extracted selector. Native execution of the rest of the generated application and the compiler itself is tested.

[TargetTest](../modules/driver/src/test/scala/vow/driver/TargetTest.scala) compiles generated modules and checks the public Scala API. CI runs the same test applications on the JVM and with Scala Native, checking both outputs against the same expected results.
