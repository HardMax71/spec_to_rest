---
title: "Model-based testing"
description: "Generate a history from a model or ask whether a recorded history fits it."
---

The desk log shows three events. Ann returned copy 7. Ben's hold disappeared. Ann
borrowed the copy again. Is there any legal history that could explain what happened?

## Run the comparison in either direction

A test generator starts with a model and chooses actions to try against a service.
A trace checker starts with observations and looks for a model execution that could
have produced them. Both need an adapter. Does a database row mean a loan was
requested, approved or committed? At what point does the model record it?

```mermaid
flowchart TD
  M["Model"] -->|choose actions| A["Drive the service"]
  A --> R["Record observations"]
  R --> C["Look for an allowed history"]
  M -->|supply rules| C
```

If the log omits a cancellation, the history might be legal after all. If it records
a return twice, the adapter might be observing two layers of the same transaction.
Investigate the mapping before assigning blame.

## What counts as a match?

A deterministic reference model can predict one answer. A nondeterministic model
might permit several. If either desk may win a race, check that the observed winner
is among the allowed outcomes and that exactly one loan succeeded.

One formal relation, [input-output conformance](https://pure.tue.nl/ws/files/3751106/359846895752311.pdf)
or ioco, compares outputs after each suspension trace of the specification. The
implementation's possible outputs must be a subset of those allowed by the spec.
Quiescence, the observable absence of output, counts too. The usual formulation
assumes an input-enabled implementation. Applying this idea to HTTP requires a choice
about timeouts and which observations count as silence. Running a finite selection
of traces covers only that selection.

## Lessons from practice

[Spec Explorer](https://learn.microsoft.com/en-us/archive/msdn-magazine/2013/december/model-based-testing-an-introduction-to-model-based-testing-and-spec-explorer)
illustrates slicing a model into manageable scenarios. [NModel](https://jon-jacky.github.io/NModel/)
offers tools for exploring a model and generating tests. For the library, a useful
slice might have just two readers and one copy. A second slice needs two copies to
detect accidental deletion of an unrelated loan.

[Cirstea and colleagues](https://arxiv.org/abs/2404.16075) study validating distributed
program traces against TLA+ specifications. [MongoDB's account](https://www.mongodb.com/company/blog/engineering/conformance-checking-at-mongodb-testing-our-code-matches-our-tla-specs)
describes an attempt where the traces never matched. It is worth reading precisely
because the correspondence between a model and its instrumentation proved difficult.

When all we have is an interface description, [contracts and fuzzing](/research/spec_to_test_tools_research/contract-and-fuzzing)
offer a different starting point.
