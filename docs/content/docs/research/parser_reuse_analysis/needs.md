---
title: "What must a parser preserve?"
description: "Use a reservation rule to decide whether another language's frontend would save work."
---

A parser for a nearby language can be an attractive shortcut. To compare candidates,
start with a rule rather than a list of keywords.

```spec
copy in holds implies holds[copy] = reader
```

This fragment of [Borrow](/examples/library.spec) lets an unreserved copy go to any
eligible reader. For a reserved copy the identity matters. A frontend needs to preserve
the grouping, the map lookup and the scope of both names.

## Read the surrounding declarations

The service declares `holds: CopyId -> lone ReaderId`. A copy can have no reservation.
The inputs to `Borrow` name a copy and a reader. The body then describes a change
to the loans and holds. Read `holds` and `holds'` as two views of the same state field.

| Part of the source | Question for a candidate frontend |
| --- | --- |
| Types, refinements and inherited fields | Where does a reader ID get its constraints? |
| Maps, sets, sequences and options | How do we represent an absent entry? |
| Quantifiers and helper definitions | Which declaration binds each name? |
| Preconditions, effects and transitions | Which snapshot supplies each value? |
| Security and HTTP overrides | Can metadata refer to the same operation as a rule? |
| Temporal clauses | Can a later stage recover which property the author asked about? |

These are separate tests. A parser could preserve every token in a string attribute
yet leave the most difficult expression parsing to us.

## What counts as reuse?

Try a valid example, then misspell `reader` inside the lookup. Can the frontend give
us an expression tree and point to the exact characters that need editing? Can we
carry the span through translation? Would we have to maintain a fork to extend the
grammar?

Start with [formal languages](/research/parser_reuse_analysis/formal-methods), then
try [API languages](/research/parser_reuse_analysis/api-languages). They offer two
different starting points for the same service.
