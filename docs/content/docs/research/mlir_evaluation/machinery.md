---
title: "What MLIR offers"
description: "Follow one loan lookup through a possible MLIR design."
---

Suppose two parts of the compiler both need to simplify a lookup in a map after an
update. If they use different representations, they may need two implementations
of the same rule. [MLIR](https://mlir.llvm.org/docs/LangRef/) gives compiler authors
a way to define operations and share the passes that transform them.

## A dialect for loans?

A dialect is a vocabulary of operations, types and attributes. A service dialect could
have operations for reading a map, testing membership and updating a key. We would
want these operations to work for an inventory or a booking system too. "Loan" is a
name supplied by a user. "Map update" is a concept the compiler understands.

MLIR gives each result a name that refers to one definition. In this example we could
keep two values, the loans before Ann checks out and the loans after the update.
We can still use the old value when checking the frame condition for copy 8.

```mermaid
flowchart TD
  A["Loans before Borrow"] --> U["Update copy 7"]
  U --> B["Loans after Borrow"]
  A --> X["Compare the entry for 8"]
  B --> X
```

An [operation definition](https://mlir.llvm.org/docs/DefiningDialects/Operations/)
can describe the operands and result types, provide builders and check structural
constraints. The verifier for a map update could check that the key matches the map's
key type. Deciding whether a particular loan is allowed is a separate problem.

## Where the frontend fits

MLIR has a textual form for its own operations. The library still needs a parser for
the author's notation. In the [Toy tutorial](https://mlir.llvm.org/docs/Tutorials/Toy/Ch-1/)
a custom frontend reads the source. A frontend can also build operations directly.
Either way it must retain source locations for the reader.

## What we would have to build

Choose representations for operations, regions and symbol references. Define the
[attributes and types](https://mlir.llvm.org/docs/DefiningDialects/AttributesAndTypes/).
Specify which rewrites are legal. TableGen can generate parts of the implementation
and CMake can drive a build. [IRDL](https://mlir.llvm.org/docs/Dialects/IRDL/) offers
another way to describe dialects at runtime.

The question is how much of that investment we could share across the [outputs we
care about](/research/mlir_evaluation/mismatch).
