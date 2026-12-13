---
title: "Why keep a service grammar?"
description: "Reuse a parser generator while keeping ownership of service syntax and meaning."
---

In a library spec, a field declaration, a borrowing rule and an HTTP override can all
refer to the same operation. We want an author to be able to rename the operation
and get a useful error at any reference left behind.

## The deciding test

Try porting the [reservation example](/examples/library.spec) to another frontend.
Keep a record of what survives as a first-class node, what needs an annotation and
what must be parsed a second time. Count the adapters required for the round trip.

A score based on the number of familiar keywords would give an enum declaration and
an expression with nested binders the same weight. In this project a lost binder can
change the result of verification. A different spelling of `enum` is much cheaper
to accommodate.

## What to reuse

[ANTLR](https://www.antlr.org/) can generate a lexer and parser from the service
grammar. We can reuse its parsing machinery while defining the relationship between
a source clause and a service operation ourselves.

```mermaid
flowchart LR
  S["Spec text"] --> P["Generated parser"]
  P --> B["Build service model"]
  B --> D["Check declarations"]
  B --> E["Translate expressions"]
```

This choice leaves work for us. A parser can consistently pick a reading that
surprises the author. Write paired examples for precedence, check associativity,
and compare the resulting trees with explicitly grouped expressions. Keep a negative
case for a misspelled field and one for a missing delimiter.

## What would change the decision?

If the primary input became an existing Smithy service, preserving that service's
names, traits and tooling could outweigh the costs of a separate contract language.
An importer could feed the same intermediate representation. We would still need
the author to supply missing state and behavioral rules.

See the [grammar rationale](/research/spec_language_design/grammar) for the notation
and [parser implementation](/pipelines/parser-implementation) for its translation.
