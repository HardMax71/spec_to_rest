---
title: "What a verdict depends on"
description: "Audit the path from a sentence about the library to a claim about a solver result."
---

Imagine a report says that returning copy 7 preserves Ben's hold. Before trusting it,
find the check that actually asks that question.

The invariant "every hold refers to a member" still holds if `Return` deletes all
reservations. A proof that preserves this invariant alone leaves Ben unprotected.
We need the stronger promise `holds' = holds` and evidence about the code that implements it.

## State the claim first

A trusted computing base (TCB) is the collection of components whose correctness we
rely on for a particular claim. Changing the claim changes the list. For the
[expression theorem](/research/translator_soundness/theorem) we rely on the formal
definitions and Isabelle's proof checking. To rely on a command run on a laptop we
need to follow a longer path.

```mermaid
flowchart TD
  A["Spec and intended policy"] --> B["Parse and resolve names"]
  B --> C["Plan checks and prepare expressions"]
  C --> D["Translate to abstract SMT"]
  D --> E["Construct Z3 query"]
  C --> F["Construct bounded Alloy model"]
  E --> G["Interpret the solver result"]
  F --> G
  G --> H["Report a verdict and evidence"]
```

## Audit the handoffs

| Boundary | What to check | A mistake worth testing |
| --- | --- | --- |
| Source to model | Precedence, binding and source locations | The lookup refers to a different reader. |
| Model to obligation | Invariants, assumptions and unchanged fields | No obligation mentions the missing hold. |
| Rewriting | Expansion of functions, capture and range bounds | A helper tests a shadowed name. |
| Expression to abstract term | The theorem's hypotheses for this expression | The lookup has no defined value. |
| Extracted implementation | Code generation, build inputs and source drift | The binary uses an older definition. |
| Abstract term to Z3 | Sorts, conversions, declarations and builtin interpretations | Absent and present keys collapse to the same value. |
| Alloy model | Signature scopes, integer bounds and encoded relations | The model cannot contain two distinct readers. |
| Solver to report | Solver, timeout, inversion, decoding and locations | A counterexample is displayed as a success. |

The Isabelle proof concerns one of these handoffs. A second solver can expose
disagreement on an emitted query. It cannot tell us whether we should have emitted a
different query. Replaying a query also differs from checking a solver's proof with
an independent proof checker.

## Read the result in context

For consistency, a satisfying assignment can establish that *some* state meets the
rules. For preservation, a satisfying assignment to the counterexample query refutes
the claim. In a failed consistency check there may be no witness to print at all.
A timeout, a skipped translation and a checked negative answer require different action.

Keep the check kind, scope, trust label, raw query and interpreted result together.
[Verification reports](/pipelines/verification/diagnostics) and
[replay artifacts](/pipelines/verification/certificates) show how to inspect them.

## When the claim is about a running library

Add the generated or handwritten body, database adapter, transaction policy and codecs
to the audit. Ask whether two desks can both read the same available copy. Try the
[history test](/research/test_generation/strategy) against the service. This is a new
claim with new ways to fail, even if every expression translated perfectly.
