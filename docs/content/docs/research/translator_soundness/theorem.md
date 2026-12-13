---
title: "What the translation theorem proves"
description: "Follow one expression from its source meaning to the mathematical model of an SMT term."
---

Suppose a solver finds that Ben may borrow copy 7. We wrote a rule about the holder
of the reservation. The solver saw a formula. How do we know the two mean the same
thing?

Start with one expression, `holds[copy] = reader`. Give the evaluator a state in which
the hold exists, bind `copy` to 7, and bind `reader` to Ben. We want the translated
expression to give the same answer when we encode that state and those bindings.

## What the theorem says

Here is the statement from
[DirectSound.thy](https://github.com/HardMax71/vowfox/blob/main/proofs/isabelle/Vowfox/soundness/DirectSound.thy#L929-L935).

```text
theorem translate_soundness_standalone:
  assumes "eval fs ps fuel s st env e = Some v"
      and "translate enums e = Some t"
      and "enums_wf s enums"
      and "builtins_reserved fs ps"
  shows "smtEval (correlate_model s st) (correlate_env env) t = Some (value_to_smt v)"
```

Read all four assumptions together. The source evaluator returned a value with the
given fuel. Translation returned a term. The enum information agrees with the schema
as required by `enums_wf`. The function and predicate tables respect reserved builtins.

Under these conditions, evaluating the term in the corresponding mathematical model
and environment returns the encoding of the source value. The statement covers every
instance satisfying the premises. A missing map key that leaves evaluation undefined
cannot be justified by this implication.

## Two ways to get the same value

```mermaid
flowchart TD
  E["Source expression"] -->|evaluate| V["Source value"]
  E -->|translate| T["Abstract SMT term"]
  V -->|encode| R["Encoded value"]
  T -->|evaluate in corresponding model| R
```

A [companion theorem](https://github.com/HardMax71/vowfox/blob/main/proofs/isabelle/Vowfox/soundness/DirectPreservation.thy#L529-L534)
starts from a typing derivation and a state and environment in strict agreement with
the typing context. It establishes that translation succeeds and that any successful
evaluation gives a value of the declared type. Evaluation may still fail. Translation
success by itself establishes no typing derivation.

## From the theorem to a service

Isabelle can [export the definition](https://github.com/HardMax71/vowfox/blob/main/proofs/isabelle/Vowfox/codegen/Codegen.thy)
used for translation. The proof stays in Isabelle. To justify a service verdict we
also need to know how the parser built the expression, which assumptions went into
the query, how the term reached a solver and how the answer was read.

[Where the premises apply](/research/translator_soundness/verified-subset) and the
[trust audit](/research/tcb_audit) examine those boundaries.
