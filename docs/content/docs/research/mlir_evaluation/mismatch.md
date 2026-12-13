---
title: "Which passes would we share?"
description: "Test the case for MLIR on a rewrite where preserving meaning takes work."
---

Ann borrows copy 7. What does the loan map say about copy 8 afterwards?

Most readers can answer without constructing a new map. A compiler can make the same
simplification, provided it knows the keys are different.

## An attractive rewrite

Consider reading key $j$ after writing value $v$ at key $i$ in map $m$.

$$
\operatorname{read}(\operatorname{write}(m,i,v),j) =
\begin{cases}
v & i = j \\
\operatorname{read}(m,j) & i \ne j
\end{cases}
$$

For a partial map, the second branch needs the original lookup's definedness
conditions. If copy 8 had no loan, the rewrite must preserve that absence. A pass that
knows only that both keys are integers cannot discard either branch when the numbers
arrive as request parameters.

## Follow it to three consumers

An SMT encoder might benefit from a smaller formula. MLIR has an
[SMT dialect](https://mlir.llvm.org/docs/Dialects/SMT/) worth considering for that
experiment. A bounded relational model can instead represent a map as pairs and
ask whether a pair exists. A Dafny contract can leave the map update intact and let
the prover handle the lookup.

The HTTP renderer has a different need again. It may rely on the shape of the update
to identify the resource being changed. Simplifying away the evidence before the
[convention engine](/research/convention_engine/ruleset) sees it could change the
generated route.

## The cost to measure

[Dialect conversion](https://mlir.llvm.org/docs/DialectConversion/) gives us tools to
say which operations are legal at each stage. We still have to define the meaning of
partial lookup, bind quantified variables, keep source locations and connect the
result to the [translation proof](/research/translator_soundness/theorem).

Count how many consumers can use the same pass with the same semantics. Compare that
saving with the cost of the new conversion and the tests needed to trust it. The
[decision](/research/mlir_evaluation/verdict) depends on that comparison.
