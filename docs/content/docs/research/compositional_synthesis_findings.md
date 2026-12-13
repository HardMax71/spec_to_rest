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

[DafnyCOMP](https://proceedings.iclr.cc/paper_files/paper/2026/file/c04d37be05ba74419d2d5705972a9d64-Paper-Conference.pdf)
examines reasoning across multiple functions. The ICLR 2026 paper separates independent
sampling from turns with verifier feedback. The chain results illustrate how hard it
can be to supply sufficient contracts for callers. Use the paper's protocol when
comparing figures. The [preprint](https://arxiv.org/abs/2509.23061) and conference
version report different experiments.

[Re:Form](https://arxiv.org/abs/2507.16331) studies training with formal reasoning
signals. Changing the training procedure and giving an existing model another prompt
are two different interventions.

[DafnyPro](https://arxiv.org/abs/2601.05385) works on verification annotations for
programs with existing logic. It studies a guard against changes to that logic,
removal of unnecessary annotations and reusable hints. In our experiment the candidate
body can change. Keeping the contract fixed is essential to knowing whether the new
body solves the original task.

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

## A fair comparison

Freeze the spec, surrounding declarations, model version, verifier and remaining
budget at the point of failure. Give both branches the same failed attempt. Charge
the decomposition branch for designing helper contracts, generating the helpers and
checking the caller. Reject a solution that assumes an unproved helper.

Report four counts. Both methods succeeded, hints alone succeeded, decomposition
alone succeeded, or neither succeeded. Publish the failed obligations and cost per
additional success. Repeat enough times to distinguish a useful gain from sampling
noise. Include the number of cases that never reached this experiment.

For the library, keep the same two independent checks on the final result. Can Ann
jump the queue? Did the loan for copy 8 survive? A smaller method is useful only if
the whole operation still answers both questions correctly.
