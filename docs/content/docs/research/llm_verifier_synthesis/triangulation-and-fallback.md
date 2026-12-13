---
title: "When the proof stalls"
description: "How to tell a weak specification, a bad candidate and an unfinished proof apart."
---

A verified `Borrow` deletes Ben's loan. Where would you look first?

If the contract says only that Ann now has copy 7, the candidate could satisfy every
clause. Retrying with a better model might produce a kinder implementation. The next
regeneration could lose Ben's loan again.

## Compare three accounts

Write down the policy in the librarian's words, the formal contract and a short history
with the expected result. Have someone read the history without seeing the proposed
implementation. Ask them who still has copy 8.

| Observation | Next question |
| --- | --- |
| A proof passes, but the history fails on the model | Does the contract protect unrelated loans? |
| The history passes, but verification fails | Is there another input, or does the prover need a lemma? |
| The method passes both checks, but the service fails | Did the adapter read and save the right state? |

Three accounts copied from the same translation error can agree. Independence matters.
The original example should come from someone who knows the policy.

## Spend another attempt deliberately

A syntax mistake calls for a local correction. A difficult quantified obligation may
need a proof hint. A candidate that picked the wrong data representation might benefit
from planning the update before writing it. A more capable model is another option
when the cost and disclosure rules allow it.

```mermaid
flowchart TD
  U["Unproved obligation"] --> C{"Policy clear?"}
  C -->|no| H["Ask the spec author"]
  C -->|yes| R{"Useful retry left?"}
  R -->|yes| P["Change one thing and recheck"]
  R -->|no| S["Save failure for review"]
```

Splitting the operation into smaller methods is tempting. Each helper also needs a
contract strong enough for its caller. The [decomposition study](/research/compositional_synthesis_findings)
explains how to test whether that extra work pays off.

## What a stopped run should leave behind

Keep the original contract, the failed obligation, the attempts and the cost. Mark a
placeholder as unfinished even if it builds. A method that stops immediately offers
no successful loan. The [fallback reference](/synth/compile-and-fallback) describes the
choices available when generating a project.
