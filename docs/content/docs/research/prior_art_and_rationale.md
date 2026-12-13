---
title: "Prior art and design rationale"
description: "Can we generate a REST service and check its behavior from the same specification?"
---

Ann returns a library book. Ben reserved it yesterday. Can Ann borrow it again before Ben
gets to the desk?

At one library, a reservation sets the book aside for Ben. At another, it just gets him a
notice when the book comes back. Whoever gets to the desk first can borrow it. Both libraries
can take exactly the same requests. They disagree about what the last one should do.

The idea behind Vowfox is to let a developer write that rule once. We want to use the same
specification to generate a REST service and to check the behavior of the running service.
If the library changes its policy, the tests should be able to tell the new behavior from
the old one.

## What we can learn from earlier work

[OpenAPI Generator](https://openapi-generator.tech/) can build clients and server stubs from a
description of an HTTP interface. [JHipster](https://www.jhipster.tech/jdl/getting-started/)
can generate much of an application from a model of its data. Both libraries could use
the same endpoints for loans and reservations and the same tables for storing them.
We still need to decide what a reservation entitles Ben to do.

Formal specification languages give us a way to express that policy.
[Alloy](https://alloytools.org/about.html) models relationships between values, such as the
copies on loan to each reader. [TLA+](https://lamport.azurewebsites.net/pubs/spec-and-verifying.pdf)
describes an operation in terms of the states before and after it runs. That gives us a way
to ask what should happen to Ben's reservation when Ann returns the book.

[Alchemy](https://cs.brown.edu/~sk/Publications/Papers/Published/kdfy-alchemy-trans-alloy-spec-impl/)
showed how to turn some Alloy rules into database updates and integrity constraints.
[Spec Explorer](https://www.microsoft.com/en-us/research/project/model-based-testing-with-specexplorer/)
used a model to generate tests. Work on [TLA+ trace validation](https://arxiv.org/abs/2404.16075)
shows how to check a sequence of events recorded by a running program against a model.

The hard part is connecting those uses of a model. A rule precise enough to check a recorded
result can still leave several ways to produce it. How much does a developer need to say in
the [specification language](/research/spec_language_design/survey) before a compiler can do
both jobs?

## What belongs in the specification

We propose starting with the decisions that matter to a caller. Take the library that sets
books aside. Returning a copy ends Ann's loan and leaves Ben's reservation in place.
Only Ben can borrow that copy next. When he does, the library clears his reservation.
Loans and reservations on other copies should stay intact throughout.

These rules form the contracts of the operations. In languages such as
[Dafny](https://dafny.org/dafny/OnlineTutorial/guide), a contract says what the caller must
supply and what the operation promises in return.

Writing the promises together gives us a chance to catch contradictions early. Suppose we
also say that a copy can have a reservation only while it's on loan. When Ann returns the
book, we have to end her loan and keep Ben's reservation. No result can satisfy all three
rules. We'd like the compiler to show the author that sequence before it generates any code.

How to store a loan is a separate choice. [Conventions](/research/convention_engine/comparison)
can supply defaults for database tables and HTTP routes. The library should be able to
change its policy without asking every branch to update its checkout software.

A contract can leave room for several solutions. Suppose the library lets Ben reserve a
title instead of a particular copy. Two copies come back together. Either might do.
If Ben needs to pick it up at a particular branch, the author has to say so. A test
that checks only the title can't catch a trip across town.

Finding a program that satisfies a contract is the goal of program synthesis.
[Rosette](https://emina.github.io/rosette/) shows how a solver can search for such a program.
[SynVer](https://www.cs.purdue.edu/homes/bendy/papers/SynVer/) explores how language models
can propose programs and help construct proofs. The key decision is to keep the
developer's contract fixed. If a candidate fails, the reason it failed can guide the next attempt.

## How we could test the idea

Give both libraries the same catalogue, members and HTTP interface. Change just the rule
that decides who may borrow a reserved copy. Can we generate both versions without editing
either service or its tests by hand?

Write down a few expected outcomes independently of the compiler. Ann borrows copy 7, Ben
reserves it, and Ann returns it. Now try to lend it to Ann again. The first library should
refuse and let Ben collect it. The second should accept Ann's request. In both libraries,
a loan on copy 8 should survive untouched.

That independent check matters because a compiler that misreads the rule could make the same
mistake in the service and its tests.

Now swap the generated test suites. Each suite should pass against its own service and fail
against the other on Ann's second attempt.

[Stateful testing](https://hypothesis.readthedocs.io/en/latest/stateful.html) lets us try longer
sequences. What happens if Ben borrows and returns another copy while he's waiting? Can Ann
borrow copy 7 after Ben has collected it and brought it back?

Across a range of rule changes, we'd measure two things separately. How often can we change
the service by editing only its specification? And how often do the generated tests catch a
service that still follows the old rule?
