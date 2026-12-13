---
title: "From a rule to a test"
description: "How can a test tell whether Ben really gets the next loan?"
---

Ann has copy 7. Ben has reserved it. Ann returns it, then tries to borrow it again.
Both libraries in the [opening example](/research/prior_art_and_rationale) can accept
the same JSON. Only the priority library should turn her away.

## Give the test an independent expectation

Before sending a request, write down the model state. For this test it is enough to
remember two facts about copy 7, its current borrower and the holder of its reservation.
Apply the [reservation rules](/examples/library.spec) to predict the next decision.

| Request | Loan after the request | Hold after the request |
| --- | --- | --- |
| Ann borrows | Ann | None |
| Ben reserves | Ann | Ben |
| Ann returns | None | Ben |
| Ann tries again and is refused | None | Ben |
| Ben borrows | Ben | None |

The fourth row needs special care. A precondition describes when an operation is
allowed. It doesn't by itself specify the HTTP error or guarantee that a rejected
request leaves the database alone. To test that stronger API policy, state it explicitly
and observe the state after the refusal.

## Decide what to observe

```mermaid
flowchart TD
  A["Known starting state"] --> M["Predict with the model"]
  A --> S["Send a request to the service"]
  M --> C["Compare outcomes"]
  S --> O["Observe response and state"]
  O --> C
  C -->|agreement| N["Try the next request"]
  C -->|difference| R["Shrink and replay"]
```

A response can say "success" after writing the wrong row. Follow it with a lookup.
A lookup that reads the same faulty cache may hide the bug. A separate state view
can help, provided we understand what it observes. If we always take the next expected
state from the server we can absorb yesterday's mistake into today's prediction.

## Make failures repeatable

Start each history with a known setup and keep the seed, requests and replies. Shrink
a failing history by removing calls while preserving the failure. If removing Ann's
first loan makes the reservation invalid, the shorter history no longer explains the
same problem.

This is a test design. To see which parts can run against a particular generated
service, consult [test generation](/pipelines/test-generation) and its skip report.
