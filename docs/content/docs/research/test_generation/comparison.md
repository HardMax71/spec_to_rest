---
title: "Choosing a test oracle"
description: "What can each source of expected behavior tell us about a loan?"
---

An oracle is the rule a test uses to decide whether an observation is acceptable.
Choose one by imagining a specific mistake.

| Mistake | An oracle that could expose it |
| --- | --- |
| The response omits `borrower` | A required field in the response schema |
| A client can no longer decode the response | A recorded consumer interaction |
| A lookup returns the last reader to borrow any book | A property relating the request and a prior loan |
| A return silently removes Ben's reservation | A state model and the next attempted loan |
| Two desks both confirm the same loan | A concurrent history with a rule for acceptable orderings |

## What a schema can tell us

[Schemathesis](https://schemathesis.readthedocs.io/en/stable/explanations/stateful/)
can connect operations and reuse a value from a response. Reaching a second endpoint
is valuable even before we add any custom assertions. To detect the lost reservation
we still need to tell the test what a reservation means. A developer can supply that
knowledge in a hook, a dedicated test or a model.

[Pact](https://docs.pact.io/getting_started/how_pact_works) starts with interactions
that a consumer needs. A circulation terminal and a reporting application may depend on
different parts of a response. Check both contracts if both matter.

## What a model adds

A [state machine](https://hypothesis.readthedocs.io/en/latest/stateful.html) gives us
a compact way to describe legal next actions and compare observations after each one.
A person can write this by hand. Generating it from the spec is attractive because
a new operation or stronger invariant then has one place to start.

There is a risk of sharing the same error between the implementation and the oracle.
Keep a few independently chosen stories such as Ben's reservation. Run a separate
experiment with two desks if simultaneous requests matter. A serial history cannot
reproduce every race between a read and a write.

The [survey of test tools](/research/spec_to_test_tools_research/property-based)
examines the mechanics of generation, model execution and contract checks.
