---
title: "Why a service language?"
description: "Which rules belong in the contract, which can follow from conventions, and what a new language would cost."
---

Ben has a reservation on copy 7. Ann brings it back. A developer sees that the copy is
no longer on loan and marks it available. A librarian sees Ben's name on the slip and
puts it behind the desk.

Both agree on the facts. The word *available* hides the important question. Available to whom?

The [survey](/research/spec_language_design/survey) gives us several ways to describe
a loan. Before we design another language, it's worth trying to add the reservation rule
to the ones we already have.

## Start with the API

The checkout screen already sends a copy number and a reader number. We could describe
that request in [TypeSpec](https://typespec.io/docs/libraries/http/operations/) or [Smithy](https://smithy.io/2.0/spec/service-types.html#resource), along with the reply
for a reserved book. In [OpenAPI](https://spec.openapis.org/oas/v3.1.0.html#schema-object)
a schema can constrain a whole object. A [link](https://spec.openapis.org/oas/v3.1.0.html#link-object) can even say how to use
part of one response as input to another operation.

Now replay Ann's request twice, starting with different reservations. The request body is
identical. The correct answer depends on a fact the server remembers, possibly from a
different branch.

We could add a custom annotation for that fact. For a service with one exceptional rule,
that might be enough. But we also need to say when a reservation starts, what keeps it
alive and which operation clears it. Once the annotation can refer to an earlier state
and constrain a later one, we've started designing a language for behavior.

## Start with a model

[Alloy](https://alloytools.org/spec.html) gives us a concise way to say that a copy has at most one reservation.
[TLA+](https://lamport.azurewebsites.net/tla/book-02-08-08.pdf) and [Quint](https://quint-lang.org/docs/lang) let us follow it through a return and a new loan.
Both can describe structured data with records. We'd want this view if the main question
were whether two branches could disagree about who has the book.

To generate a service, we also need to know who supplies each value. Consider the statement
"the borrower of copy 7 is Ann." Is Ann the reader asking to borrow the copy, the answer
to a lookup, or the name we expect the desk to report in a test?

We could settle that with a naming convention over model parameters. Explicit `input`
and `output` declarations put the distinction where an author can review it. They also
tell a test generator which values it has to choose and which it should observe.

## Start with the program

In [Dafny](https://dafny.org/v4.11.0/DafnyRef/DafnyRef) we could write a checkout method with a contract, implement it
and prove that it respects reservations. A finite map already gives us the partial
function we need. This is a good starting point when a team wants to verify its own
algorithm for allocating copies.

We'd like to ask an earlier question. If the library gives us the policy,
can we produce a checkout method that follows it? We'd like to keep the policy when
the implementation changes, and use it to judge a second implementation too.

## What we'd ask the author to write

Give the author a name for each fact the library remembers. Here `loans` and `holds`
both relate a copy to a reader. A *hold* is a reservation that gives its owner first
claim. Keeping the two relations separate lets Ben hold the copy while Ann still has it.

Four conditions decide whether the checkout can go ahead.

```spec
requires:
  copy in copies
  reader in members
  copy not in loans
  copy in holds implies holds[copy] = reader
```

Read the last line from Ann's point of view. If there's no hold, she can take a free
copy. If there is one, the name on it must be hers. The other three conditions apply
in either case. A successful loan also has to record the borrower and clear just that
copy's hold. Those promises belong in `ensures`.

A precondition describes when the successful operation applies. It leaves open how
to refuse Ann's request. If clients depend on a particular status, an explanation
or a guarantee that a refusal leaves Ben's hold alone, we need to specify those
parts of the interaction too.

[Conventions](/research/convention_engine/comparison) can supply choices such as a route
for `Borrow` or a way to store the loans. Inferring who gets the book from a route name
would make a library policy depend on the spelling of an endpoint.

## When would a new language earn its keep?

A new language costs us a parser, tooling and an explanation of what each expression means.
It also costs every author time to learn it. We should compare it with a smaller extension
to an existing language on the same changes to the library.

Try changing the reservation policy while keeping the API fixed. Then change the route
while keeping the policy fixed. Count how many places an author has to edit each time,
and try the old service against the new tests. If an annotation on the API gives us
equally precise checks with less to maintain, that's a reason to prefer the annotation.

A harder change is to let several readers wait for a copy. Can we express who comes
first just by replacing a single name with a collection? That depends on what the
[type system](/research/spec_language_design/type-system) can tell us about order
and repetition.
