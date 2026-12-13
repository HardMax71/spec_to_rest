---
title: "Parsers and language extensions"
description: "Compare tools for defining a notation, editing it incrementally and compiling complete files."
---

Suppose the author changes `copy in loans` to `copy not in loans`. We want the editor
to update the highlighting during the edit. We want a compiler to recognize the final
rule, and a solver to tell us what it allows. Different parts of that work favor
different tools.

## Start with an extensible language

[Racket](https://racket-lang.org) lets us define new notation on top of a programming
language. [Rosette](https://emina.github.io/rosette/) adds symbolic evaluation and
solver queries. A small experiment could define a symbolic reader and ask for an
input where two loan policies disagree.

Someone still has to encode the map, the allowed states and the observations that count
as different. A solver-aided language makes it easier to try encodings. It doesn't
select the intended one for us. When evaluating distribution, account for the
[runtime and libraries](https://docs.racket-lang.org/raco/exe-dist.html) as well as the
source.

[Cloudflare's policy engine account](https://blog.cloudflare.com/topaz-policy-engine-design/)
is instructive about where to put this work. An expensive symbolic check can happen
before deployment even when the policy itself has to run on each request.

## Start with the editing loop

[Tree-sitter](https://tree-sitter.github.io/tree-sitter/) can update a syntax tree
after edits. That tree can include missing or erroneous parts. It is useful for
highlighting the rest of the operation while the author finishes the condition.
Before compiling, check for errors and incomplete input. Getting a tree back is
insufficient.

## Start with the compiler

[ANTLR](https://www.antlr.org/) generates rule contexts and visitor interfaces for a
grammar. A builder can read those contexts and create a service model with source
locations. The generated parser can run on the JVM regardless of which framework
the resulting service will use.

The [service grammar](https://github.com/HardMax71/vowfox/blob/main/modules/parser/src/main/antlr4/Spec.g4)
also contains Java lexer code. Moving this frontend into a browser would need a plan
for that behavior. A second parser for an editor would need agreement tests for the
same reason. See [the decision](/research/dsl_compiler_frameworks/decision).
