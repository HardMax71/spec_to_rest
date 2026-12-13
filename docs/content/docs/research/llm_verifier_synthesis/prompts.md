---
title: "What goes in a prompt"
description: "Give the model enough information to repair the body while keeping the contract fixed."
---

Suppose the first attempt at `Borrow` forgets Ben's loan. Asking the model to "keep
existing data" leaves a lot open. The failed equality already says exactly what to keep.

## The first attempt

Start with the names and types the candidate can use. For the [loan model](/examples/library-loans.spec)
that includes `Loan`, the state fields, the invariant and the generated method declaration.
The method is the unit of work. An ORM tutorial and a copy of the router would distract
from the map update.

A small example of a similar operation can teach notation. For example, a method that
updates a single key shows how to write `m[key := value]`. An example that silently
assumes a copy can have several borrowers would teach a different policy. Select examples
by the kind of operation and keep their assumptions visible.

The response needs a clear boundary too. A fenced method gives the tool somewhere to
look for a candidate. The original declaration remains the authority when assembling
the file for verification. A textual check for changed clauses is useful early feedback.
The proof still needs to run on the assembled file, including the assumptions introduced
by helpers.

## A repair request

Here is how a person might summarize [the failed attempt](/research/llm_verifier_synthesis/walkthrough).

```text
Keep the declaration of Borrow.
The postcondition on st.loans was not proved.
Your update starts from map[]. The postcondition starts from old(st.loans).
Keep the other keys. Return the revised method.
```

This separates the verifier's observation from our proposed diagnosis. A machine can
often recover a category, location and clause from verifier output. A concrete valuation
is useful when available. Without one we can still ask whether the candidate discards
an input it was supposed to preserve.

## When to add a hint

If the body already computes the right map, changing it again may be counterproductive.
Try an assertion that relates the lookup of an unrelated key before and after the
update. If the assertion fails, we have narrowed the question. If it succeeds, it may
supply the prover with the missing step.

[DafnyPro](https://arxiv.org/abs/2601.05385) studies proof annotations and reusable
strategies. To measure their value here, hold the model, task, retry limit and verifier
fixed, then compare repairs with and without the hint. Record how often a hint introduces
a new failure too. [Fallback choices](/research/llm_verifier_synthesis/triangulation-and-fallback)
matter once the same obligation keeps coming back.
