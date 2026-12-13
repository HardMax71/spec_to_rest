---
title: "What should a template decide?"
description: "Keep the decision to expose a loan separate from how a framework spells the route."
---

To look up a loan, an Express handler reads `/loans/:copy`. FastAPI uses
`/loans/{copy}`. Both need to know that `copy` identifies a loan and that an empty
result means the loan wasn't found. Which part of the compiler should decide each fact?

## Decide once when the meaning is shared

The [convention engine](/research/convention_engine/ruleset) has the context to choose
the resource, method, parameter and response. Give the renderer that decision in a
form it can inspect. If each target infers the method from the operation name, a rename
can turn a read into a write on one platform.

The framework still owns some real decisions. A path parameter arrives as text in
Express. The handler needs to convert it before issuing a query. A FastAPI type
annotation can perform that conversion. An abstract instruction to "emit parameter"
would hide the error path. Each target needs to decide how conversion failures reach
the client and test that choice.

## Draw the boundary through one file

Take a router. Its imports depend on the operations in the service. Its registration
syntax depends on the framework. Its indentation depends on the language. A practical
division of work is to prepare the list of routes and imports in code, then let a
[Handlebars template](https://github.com/jknack/handlebars.java) lay out the source.

That choice has a cost. A typed record helps the code that constructs it. A misspelled
field in a template or a missing resource can still survive compilation of the generator.
Render a small project, compare the emitted text and build the result with its native
tools. Each check can catch an error the others miss.

## When a template isn't enough

If `Borrow` is implemented by a verified method, the service must construct the input
state, call the method and persist its result. A well-formed call site can still read
the wrong copy. The boundary needs its own [behavioral tests](/research/test_generation/strategy).
Keep this code small enough that a reader can trace an individual field across it.
