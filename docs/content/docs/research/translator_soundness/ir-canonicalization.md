---
title: "One expression language"
description: "How sharing a datatype removes a translation boundary and leaves the important questions visible."
---

Imagine maintaining two versions of `holds[copy]`. One is built by the parser and
one is small enough to use in a proof. Before applying the theorem, we need a third
piece of work. Show that converting the first version to the second preserves the
lookup, including the case where the key is absent.

## Remove a conversion

A single family of constructors lets the parser and translator talk about the same
expression. The [Isabelle IR](https://github.com/HardMax71/vowfox/blob/main/proofs/isabelle/Vowfox/core/IR.thy)
and its [Scala export](https://github.com/HardMax71/vowfox/blob/main/modules/ir/src/main/scala/vowfox/ir/generated/VowfoxGenerated.scala)
illustrate that choice. One representation can contain expressions that only some
consumers know how to translate. Each consumer needs a visible way to decline.

## What can still change

A helper such as `mayBorrow(copy, reader)` can hide a guard. Expanding it before
classification can expose a supported expression. It can also introduce a mistake
if the substitution captures a name. Test a helper whose parameter has the same
spelling as a binder at the call site.

Similarly, rewriting a comprehension into a range operation may simplify a query.
If the rewrite drops one endpoint, the theorem about the rewritten expression will
still say exactly what it said before. We need a separate reason to trust the rewrite.

## Keep the evidence for each check

[Dispatch](https://github.com/HardMax71/vowfox/blob/main/proofs/isabelle/Vowfox/codegen/VerifierDispatch.thy)
is another place where agreement matters. A precondition check asks for an example.
A preservation check looks for a counterexample. Both may use the same source
expression. The answer "satisfiable" has opposite implications for those two goals.

Keep the check kind, backend and outcome together. Make a missing translation
distinguishable from an unsuccessful search. The [diagnostics guide](/pipelines/verification/diagnostics)
shows how to read an individual result. The [trust audit](/research/tcb_audit)
takes a wider view of the remaining obligations.
