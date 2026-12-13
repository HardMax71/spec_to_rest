---
title: "States, traces and programs"
description: "Match the scope of the verification claim to the evidence a tool can produce."
---

"Ben can borrow copy 7" can mean at least three things. The rules permit a loan to Ben.
Starting from today's queue there is a way for him to get it. Or every fair execution
eventually lends it to him. Each reading needs a different argument.

## Find a state

[Z3](https://microsoft.github.io/z3guide/) has theories for arithmetic, arrays, strings
and other values. An encoding can use an array for a map and a separate predicate for
which keys are present. A missing key and a key associated with zero must stay distinct.

[Alloy](https://alloytools.org/about.html) makes it convenient to describe the relation
between copies and borrowers directly. A small scope can already expose two borrowers
for the same copy. For a negative result, record the bounds, including the integer
bit width. The tools overlap. Both can represent many of the same examples.

## Find a history

Start with Ann's loan and Ben's hold. Enumerate possible returns, cancellations and
borrows. What rules keep another reader from going first? What if Ann never returns
the book?

[TLC](https://lamport.azurewebsites.net/tla/tools.html) explores states of a configured
TLA+ model. [Apalache](https://apalache-mc.org/docs/apalache/index.html) offers symbolic
checking, including bounded searches. [Quint](https://quint-lang.org/docs/lang) is
another language for writing state machines. [Alloy 6](https://alloytools.org/alloy6.html)
also supports temporal models and can check unbounded time with finite object scopes.
Tool support alone leaves the author responsible for the initial condition, transitions
and fairness assumptions.

## Check a particular program

Once we have a body for `Borrow`, [Dafny](https://dafny.org/dafny/OnlineTutorial/guide)
can ask whether every admitted call satisfies its contract. Even a proof for every
call doesn't schedule the next one. A priority policy can keep Ann from jumping the
queue without making Ben visit the desk.

For the scope of the generated queries see [verification](/pipelines/verification).
The [synthesis walkthrough](/research/llm_verifier_synthesis/walkthrough) shows the
different evidence we can get from a method proof.
