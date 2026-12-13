---
title: "The synthesis loop"
description: "Who gets to decide whether a proposed implementation is good enough?"
---

A model suggests a way to lend copy 7 to Ann. It inserts the right loan, returns the right
record and passes the example in the prompt. It also deletes every other loan.

We could add a second loan to the example. That would catch this particular error. A more
useful question is whether the implementation preserves *every* other loan, however many
there were. The spec already gives us a way to ask it.

## Give the verifier the last word

In counterexample-guided inductive synthesis (CEGIS) a generator proposes a program and a
checker looks for an input that refutes it. The next proposal has to account for what went
wrong. [Rosette](https://emina.github.io/rosette/) illustrates how solvers can take on both
jobs. A language model offers another way to generate candidates when we have a large space
of possible programs and a few good examples of how to write them.

```mermaid
flowchart TD
  C["Fixed operation contract"] --> B["Propose a body"]
  B --> D{"Contract intact?"}
  D -->|yes| V["Check proof obligations"]
  D -->|no| F["Explain the failure"]
  V -->|proved| A["Review the verified body"]
  V -->|unproved| F
  F -->|retry| B
  F -->|limit reached| S["Leave the operation open"]
```

There is a difference between the ideal loop and what a verifier can tell us. A failing
proof might identify the exact postcondition it couldn't establish. It might time out.
Sometimes we can exhibit a concrete input. Only the last of those gives us a
counterexample to run. Sending a made-up value back as solver evidence would mislead the
next attempt.

## What stays fixed

The spec author sets the conditions under which the desk can lend a copy and the
guarantees after a successful loan. A candidate may choose an algorithm, introduce a
local calculation or propose a helper. It may need an intermediate assertion to help
the prover. Relaxing the guarantee that other loans survive would change the problem.

We also need a stopping rule. After several attempts at the same failing obligation, a
short explanation of the gap may be more useful to the developer than another near
duplicate. A stopped run should leave enough evidence for someone to continue by hand.

[Try two bodies for Borrow](/research/llm_verifier_synthesis/walkthrough) to see what the
checker contributes. The [synthesis guide](/synth) explains how to run each stage.
