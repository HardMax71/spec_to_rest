---
title: "Why Dafny"
description: "What a method contract buys us and what remains to check when that method becomes part of a service."
---

The loans example needs a way to talk about a collection twice, once before the request
and once after it. We also want to run the program we just checked. These two needs
explain the interest in [Dafny](https://dafny.org/dafny/OnlineTutorial/guide).

## Why a method is a useful unit

An operation already has inputs, effects and a result. A Dafny method can express what a
caller must establish (`requires`), what the body may change (`modifies`) and what it
must establish on return (`ensures`). A map update is an expression with a precise
meaning. We can use it in a contract even when the program takes several steps to compute
the same result.

Consider `Return` in the [reservation policy](/examples/library.spec). The returned copy
leaves the loan map and Ben keeps his place. A permission to modify a state object
doesn't say which entries survive. To preserve the reservation we need a condition like
`st.holds == old(st.holds)`. A proof can only protect a promise we made.

## Alternatives

An executable reference model is excellent for comparing short histories with a running
service. A bounded model finder can search many such histories without a proposed body.
An interactive proof assistant lets us state a theorem about an entire translation.
These tools answer different questions. For this step we have a specific method body,
and we want automated feedback on its obligations plus a route to executable code.

There are costs. The translation has to preserve the meaning of the source. The solver
may need help, particularly with quantified maps and loops. A loop invariant describes
what must hold at each iteration. A decreasing measure justifies termination. Dafny
can infer some measures. A timeout or an unproved assertion leaves a question open.

## What survives compilation

[The Dafny reference](https://dafny.org/v4.11.0/DafnyRef/DafnyRef) distinguishes proof-only
code from executable code. Putting a membership test in a precondition gives callers
a proof obligation. An HTTP client has no such proof. The adapter needs an executable
check on the state it actually read, and a way to reject a bad request.

That distinction matters for refinements too. If a complex format check becomes a
predicate that always returns true, a proof about that predicate gives no evidence about
the format. Supply equivalent validation at the boundary or limit the claim.

```mermaid
flowchart LR
  A["Decode request"] --> B["Read state"]
  B --> C["Check preconditions"]
  C --> D["Run the checked method"]
  D --> E["Persist and respond"]
```

Only one box contains the method body. A second request can race with the first between
reading and writing. A database can reject a value. A serializer can lose precision.
Those are good reasons to keep [service tests](/research/test_generation/strategy)
alongside method proofs.
