---
title: "Starting from a formal language"
description: "What Alloy, Quint and Dafny already express about a loan."
---

If we could borrow just one part of a formal language, the expression grammar would
be a good candidate. It has to handle binding, precedence and references to state.
Can we also use the resulting tree?

## Alloy gives us relations

In [Alloy](https://alloytools.org/spec.html), a field can connect one copy to at most
one reader. A relation with no pair for copy 7 naturally describes an unreserved copy.

```text
sig Reader {}
sig Copy { var heldBy: lone Reader }
```

The Alloy Java API can parse a module into a tree. The next question is whether to
adopt Alloy's way of describing a change as a predicate over states. Turning that
predicate back into a named service operation with inputs, a result and HTTP metadata
would require conventions of our own. Alloy also has [sequences](https://alloytools.org/quickguide/seq.html).
Their encoding matters when translating indexing and bounds.

## Quint gives us actions

[Quint](https://quint-lang.org/docs/lang) has state variables, actions and primed
references. We can describe a loan as a map update and keep other state fixed. A
[Quint map](https://quint-lang.org/docs/builtin) and an arbitrary relation offer
different operations. To represent several readers waiting for a copy we need to
choose whether to store a set or an ordered list. That choice should be visible to
the service author.

## Dafny gives us contracts

A method already has parameters, preconditions, postconditions and a place for a body.
A [subset type](https://dafny.org/v4.11.0/DafnyRef/DafnyRef) can express a positive
identifier. Here the witness shows that at least one such integer exists.

```text
type CopyId = n: int | n > 0 witness 1
```

The [Dafny grammar](https://github.com/dafny-lang/dafny/blob/master/Source/DafnyCore/Dafny.atg)
has to serve an entire programming and proof language. Reusing the whole frontend
would tie our notation to those decisions. A method declaration alone also gives no
proof of an implementation.

All three have useful ways to express a policy. None of these examples has answered
how to expose `Borrow` to a client. [API languages](/research/parser_reuse_analysis/api-languages)
start there.
