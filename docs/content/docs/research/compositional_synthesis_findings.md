---
title: "Should we split a difficult operation?"
description: "What the Dafny studies tell us and how to measure whether decomposition rescues failed attempts."
---

Suppose the verifier keeps rejecting `Borrow`. We could ask for two smaller methods,
one to create the loan and one to clear the hold. Would that make the proof easier?

The first helper has to tell its caller more than "the loan exists". The caller still
needs to know whether Ben's reservation survived long enough to authorize the loan,
whether other copies are unchanged, and what the second helper may assume. Moving
work into helpers moves some of the difficulty into their contracts.

## The decision

[Issue 227](https://github.com/HardMax71/vowfox/issues/227) considered splitting
operations automatically during fallback. The decision was to try more informative
proof hints on the original operation first. A hint can expose a missing fact about
an update without introducing another interface. That makes it a smaller experiment.
Whether it solves more of this project's difficult cases is an empirical question.

## What the studies measure

The decision record mislabels one result. In the [September 2025
preprint, section 4.3](https://arxiv.org/pdf/2509.23061v1#page=7),
**3.69% is the mean verified rate at Pass@8**. The paper reports an average
gain of 0.8 percentage points from four samples to eight. Calling 3.69%
Pass@1 or multiplying 7% by the number of operations in a service gives
a misleading forecast.

The [ICLR 2026 paper, tables 1 and 2](https://proceedings.iclr.cc/paper_files/paper/2026/file/c04d37be05ba74419d2d5705972a9d64-Paper-Conference.pdf#page=7)
uses a revised protocol. On 300 chains, the best verified rate with eight
independent samples was 2%. For three selected models, turn three of
verifier-guided repair reached 3.00% to 9.67%. The first turn counts toward
the three. Each later turn receives the previous answer and its errors.
Neither table tests a choice between two repairs for the same failed operation.

Two other results in the decision record answer different questions.

- [Re:Form v4, figure 8](https://arxiv.org/pdf/2507.16331v4#page=13)
  reports 14.0% Pass@1 on 300 out-of-domain programs for a 14B model
  after reinforcement learning. The supervised baseline scored 8.3%.
  The intervention changes the model weights.
- [DafnyPro v1, section 4](https://arxiv.org/pdf/2601.05385v1#page=4)
  adds annotations to existing programs. The headline 16 percentage
  points concern a system with several changes, including pruning and
  hints. We cannot assign that entire gain to hints or extrapolate it
  to generating an operation body.

## The denominator that matters

We want the fraction of operations rescued *among those that have already failed*.
A benchmark that starts with fresh tasks cannot supply that denominator. Even knowing
how many operations a classifier marks as candidates tells us little about how many
reach fallback.

```mermaid
flowchart TD
  A["Record failures after a fixed first attempt"] --> B["Retry one method with hints"]
  A --> C["Split and verify helpers and caller"]
  B --> D["Recheck against the original contract"]
  C --> D
  D --> E["Compare paired outcomes and cost"]
```

## What we could reproduce

The [archived cache](https://github.com/HardMax71/vowfox/tree/a4acb2f791e6251ade89969ff2885e5454bd0cec/fixtures/synth-cache)
contains 30 verified entries and one fallback skeleton. Entries can refer to
different versions of one operation. The skeleton records six attempts on
`CreateDraftOrder`, ending with a repeated postcondition violation. It
preserves the original contract and invariants, but omits the last rejected
body, full diagnostic and remaining budget. **Zero failures qualify for
an exact replay.** The rescue rate and its uncertainty remain unknown.

We can still test whether the same obligation admits both proof shapes.
We took the declarations and original method header from that skeleton,
stopping before its placeholder. The [two handwritten repairs](https://github.com/HardMax71/vowfox/tree/35528f8819715d23df5c0436ed74354a8b4b7ffc/fixtures/research/decomposition)
use the same constructor values and updates. One inserts the order directly.
The other proves `MakeDraft` and `StoreDraft` separately and uses their
contracts to prove `CreateDraftOrder`.

Each arm had one candidate, one local Dafny 4.11.0 invocation, one core,
a 30-second limit per verification task and a 35-second wall-clock limit.
Neither used a model, retries or paid tokens.

| Handwritten candidate | Verified scopes | Errors | Solver resource count, whole file | Elapsed |
| --- | ---: | ---: | ---: | ---: |
| Inline | 10 | 0 | 4,624,071 | 4.37 s |
| Split | 13 | 0 | 4,634,605 | 4.27 s |

Both passed on the only available contract. Neither won a pair.
The split proof reduced the parent's own solver work, but the helpers
accounted for most of the difference. One timing sample cannot establish
a speed advantage. This check measures feasibility and excludes the human
effort to design the helpers. **Keep the current fallback order.**

## How to compare repairs

Freeze the spec, declarations, model version, verifier, prompt and remaining
budget at the first qualifying failure. Save the failed candidate and
diagnostic together. Count excluded failures by reason, including timeouts
and missing records. Start each arm from that same checkpoint.

For a new experiment, use `synth verify --save-first-attempt <directory>`
to record the first candidate that reaches the verifier on attempt one,
its diagnostics and the remaining budget for that loop. A cache hit,
malformed reply, timeout or successful first attempt supplies no failed
program for the comparison. Keep the spec, tool versions, prompt and actual
model revision alongside the private record. The CLI records the requested
model name, which can point to different revisions over time.

1. Continue the existing repair loop with category hints on one method.
2. In the other arm, propose named helpers with contracts, verify each
   implementation, then check the caller against the untouched parent
   contract. Reject missing or unproved methods, weakened conditions,
   assumptions and timeouts.

Give each arm the same limits on requests, tokens, estimated cost and
elapsed time. Charge planning, retries, helper proofs and the final check
to that arm. Keep caches separate. Repeat with matched seeds where the
provider permits, and treat repeats on one operation as one group.

Report both wins, inline-only wins, split-only wins and joint failures.
Divide split-only wins minus inline-only wins by the number of eligible
pairs. Resample whole operations for a paired 95% interval. Publish failures,
total spend and added cost per extra verification when the gain is positive.
Revisit the decision when the interval supports a positive gain on held-out
operations under the agreed budget.

For the library, keep the same two independent checks on the final result. Can Ann
jump the queue? Did the loan for copy 8 survive? A smaller method is useful only if
the whole operation still answers both questions correctly.
