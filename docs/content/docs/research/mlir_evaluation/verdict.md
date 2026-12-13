---
title: "When to revisit MLIR"
description: "A concrete experiment for deciding when a shared transformation framework would pay off."
---

Keep the service model in [a closed family of data types](/research/implementation_architecture/ir-design).
The most valuable shared work happens while the compiler still knows about operations,
invariants and source locations. A new expression should make us review the code that
reads an expression.

## Why this fits

The surface language can describe a map update once. From that starting point the
compiler can produce a solver query, a method contract and an HTTP operation. They have
different consumers and different constraints on which details must survive. A shared
representation earns its place here. A shared sequence of optimization passes has a
less obvious payoff.

A closed type also makes it possible to define a recursive evaluator alongside the
translation proof. It constrains the shape of a term. We still need to check matters
such as type compatibility and whether the term refers to a name in scope.

## A small experiment before a migration

If the same nontrivial rewrite starts appearing in several outputs, implement
[the lookup example](/research/mlir_evaluation/mismatch) in two ways. Try a pass over
the existing tree and a pass over a small dialect. Compare them on equal keys,
different keys, a missing entry and a symbolic key.

[xDSL](https://xdsl.dev/) offers a way to prototype a dialect in Python. If the goal
is to exchange files with an MLIR tool, pin both versions and round-trip the exact
operations, types, attributes and source locations we need. Record any custom parser
or printer needed for the exchange.

Measure the time to add a second consumer, the quality of an error location after a
rewrite and the effort to package the result. Include the cost of showing that the new
pass preserves the original claim. Revisit the choice if several backends can share
that work or a new backend needs a substantial existing dialect.
