---
title: "Testing the compiler"
description: "Use small changes to reveal where the meaning of a rule was lost."
---

Change the rule "a reader may hold at most one copy" to "at most two". A surprising
number of compiler bugs could leave the emitted service unchanged. Where would you
look first?

## Find the first wrong artifact

| Evidence | What it could reveal |
| --- | --- |
| Parsed expression with locations | The limit became part of the wrong subexpression. |
| Solver query for two loans | Both versions accidentally use the old bound. |
| Generated schema and service | A check still uses a literal one. |
| A run with two copies and a third attempt | The new limit is ignored or the old one still applies. |

For a grammar change, start with a pair of expressions that differ only by parentheses.
The [precedence tests](https://github.com/HardMax71/vowfox/blob/main/modules/parser/src/test/scala/vowfox/parser/PrecedenceTest.scala)
illustrate the kind of small case worth keeping.

## Compare two answers

A golden file captures the result of a deliberate choice. It is good at exposing
unintended change in a router, a migration or a Dafny declaration. Review the diff
before replacing it. An unchanged mistake will match perfectly.

A second solver can challenge the first solver's answer on the same query. Keep
translation errors, timeouts and disagreements in separate groups. Two solvers
reading the same wrong translation can agree. A tiny reference evaluator or a
[translation proof](/research/translator_soundness/theorem) addresses another part
of the problem.

## Test the tests

Change the compiler to use a strict inequality at the boundary. Does a test fail?
If every fixture has just one copy it may take a new generator to reach two. If the
suite notices the change only in a comment, the behavior is still untested.

Finally regenerate the proof-derived source and compare it with the file used by the
build. A theorem about one version of a translator cannot settle questions about a
different binary. [Architecture checks](https://github.com/HardMax71/vowfox/blob/main/modules/arch/src/test/scala/vowfox/arch/ArchitectureTest.scala)
and build checks help keep these dependencies visible.
