---
title: "Choosing a host language"
description: "Which parts of a service compiler should influence the choice of implementation language?"
---

The librarian edits one line. The compiler has to parse it, tell the librarian which
rule now fails, ask a solver a question, and, if the rule holds, generate projects in
several languages. The best language for the generated service might have little to do
with the best language for that work.

## Start with the hardest change

Add a new expression for asking whether a reservation has expired. Find every place
that needs to understand it. There are readers of the expression in the parser, the
solver translation, tests and diagnostics. Missing a case can matter more than the
speed of visiting a syntax tree.

A closed family of data types and exhaustive pattern matching make this change easier
to review. Scala offers both on the JVM. That gives it a practical connection to
[ANTLR's Java target](https://www.antlr.org/), the [Alloy tools](https://github.com/AlloyTools/org.alloytools.alloy)
and [Z3's Java bindings](https://github.com/Z3Prover/z3). A second consideration is
that Isabelle can export Scala code for the [shared representation](/research/implementation_architecture/ir-design).

## Compare the alternatives on the same work

| Candidate | Experiment worth running |
| --- | --- |
| Java or Kotlin | Keep the JVM libraries. Measure how a new expression changes matching and the generated proof interface. |
| Rust or Go | Package the CLI for each target platform. Include the native solvers and any bridge to the proof code. |
| Python | Prototype the translation and check how unsupported cases surface before a user runs it. |
| TypeScript | Reuse editor tooling and measure the cost of the bridge to verification. |
| Scala | Exercise the generated data types on both the JVM and the native executable. |

These are questions to investigate. A score for "fast" or "easy to distribute" without
a specific project and machine would tell us more about the reviewer than the compiler.

## What the choice leaves open

A native build still needs tests for resource loading, solver packaging and startup.
A verifier launched as a separate process has its own installation requirements.
Measure a cold command separately from a warm verification run and report the input,
tool versions and hardware. That makes a later change of host possible to evaluate.

The [architecture guide](/design/architecture) maps these concerns to the project.
