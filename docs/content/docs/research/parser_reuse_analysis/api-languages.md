---
title: "Starting from an API language"
description: "How much of a lending policy can an existing interface description carry?"
---

Suppose the library hands us an API model with a `Borrow` operation and a field called
`reader`. The field is required. Its value must be positive. Can we tell whether the
reader has a card?

## TypeSpec

[TypeSpec operations](https://typespec.io/docs/libraries/http/operations/) can carry
HTTP details. A decorator can attach metadata to an operation. [Values](https://typespec.io/docs/language-basics/values/)
can be structured, so the designer has choices about how to express a condition.

A string such as `"reader in members"` is easy to attach. Someone still needs to
parse it, bind `members` to a state declaration and give the author an error location
inside the string. A structured value avoids a second text grammar at the price of
asking authors to write the structure of the expression explicitly.

## Smithy

[Smithy](https://smithy.io/2.0/spec/service-types.html#resource) connects resources,
identifiers and operations. Its [constraint traits](https://smithy.io/2.0/spec/constraint-traits.html)
can describe the permitted range of a reader number. Whether that number belongs
to the current membership depends on the state at the time of the request. We would
need a rule about the state and a way to say what changes after success.

## OpenAPI and executable services

An [OpenAPI operation](https://spec.openapis.org/oas/v3.1.0.html#operation-object)
is an excellent destination for a route and its request and response schemas. A
[link](https://spec.openapis.org/oas/v3.1.0.html#link-object) can pass a value to a
later request. The client still needs to know whether a returned copy should remain
reserved for Ben.

Starting from an executable language such as
[Ballerina](https://github.com/ballerina-platform/ballerina-lang) would let the
developer implement that decision directly. Extracting a declarative policy from an
arbitrary handler is a different task. We want the author to be able to
state the rule before choosing an implementation.

The [parser decision](/research/parser_reuse_analysis/decision) follows from where
we want to spend that effort.
