---
title: "Language workbenches"
description: "What would an editor need to know about a loan before the author finishes typing?"
---

Halfway through `holds[copy] = ` the author pauses. A useful editor might suggest
`reader`, explain its type and jump to its declaration. The file is incomplete.
A batch compiler can wait for the missing operand. An editor needs a way to help now.

A language workbench supplies more of this environment than a parser alone. Consider
the work involved in making that one suggestion.

## Langium

[Langium](https://langium.org/docs/) gives a TypeScript team a grammar, a typed syntax
tree and services for a language server. References can connect uses to definitions.
We still have to define which names are visible at the cursor. A quantifier in a
neighboring clause should have no effect on this suggestion.

A type-aware completion also needs to know what sort of value lives in `holds`.
[Typir](https://github.com/TypeFox/typir) offers building blocks for that work.
The rule that a copy ID and a reader ID play different roles belongs to the language
designer. If a separate compiler also checks it, test both on the same fixtures.

## Xtext

[Xtext](https://eclipse.dev/Xtext/) offers a JVM route with a grammar, a model,
linking and validation. Its [headless build documentation](https://eclipse.dev/Xtext/documentation/350_continuous_integration.html)
is relevant to a compiler that must run in CI. The integration question is how much
of the language model can be shared with the proof-derived expression types.

## Spoofax

[Spoofax](https://spoofax.dev/) gives language authors ways to describe syntax,
transformations and name binding. This is worth exploring when scope rules become
a substantial part of the project. A grammar that admits several readings still
needs disambiguation. Try the cases where `implies` and quantification meet and
compare the chosen reading with the [grammar examples](/research/spec_language_design/grammar).

## MPS

[JetBrains MPS](https://www.jetbrains.com/mps/) lets the author edit a model directly.
An unfinished expression can appear as a slot waiting for a value. That changes the
question from how to recover a parse to how to represent an incomplete model. A stale
reference is still possible. Try reviewing and merging two edits to the same loan rule
with the team's normal tools before choosing this authoring experience.

The [parser alternatives](/research/dsl_compiler_frameworks/parsers) are useful when
plain text and a standalone command are the starting point.
