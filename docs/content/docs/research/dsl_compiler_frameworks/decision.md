---
title: "Where to invest in tooling"
description: "Keep one authoritative reading of a complete spec and test editor assistance against it."
---

The most expensive editor bug for this project would be an editor that confidently
explains a different rule from the one the compiler verifies. Highlighting the wrong
keyword is annoying. Binding a reservation to the wrong reader changes the policy.

## A plain file as the starting point

The library should be able to review a rule in a pull request, run it in CI and send a
small example to another team. A text grammar and a standalone compiler fit that workflow.
We chose the [ANTLR approach](/research/parser_reuse_analysis/decision) for a complete
file. It also lets us review the conversion to the [service model](/research/implementation_architecture/ir-design)
separately from parsing.

For someone trying the notation, a highlighted example and a good diagnostic already
answer many questions. Try the [playground](/playground?example=library&mode=check).
Delete a closing bracket. Does the error land where you would start fixing it?

## A test for a future editor

Start with a corpus of edits to one operation. Delete a token, move a declaration,
introduce a local binder and then rename it. For each intermediate document, record
the diagnostics, the names offered for completion and how much of the file stays
usable. On complete documents compare the editor's bindings with the compiler's.

An editor service could call the compiler for semantic answers. A
[workbench](/research/dsl_compiler_frameworks/workbenches) could own the interactive
tree and use the same test corpus. Evaluate both on a cold open, successive edits and
a cross-file rename. Include the effort to update both tools after adding a clause.

## When to switch

A workbench becomes more attractive as navigation, rename and cross-file analysis
become central to writing a spec. An incremental parser becomes more attractive if
reparsing complete files is a measured source of latency. Either case should come
with evidence from ordinary editing sessions and a way to detect disagreements.
[The roadmap](/roadmap) separates those questions from the current tools.
