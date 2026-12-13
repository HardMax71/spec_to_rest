---
title: "Where the premises apply"
description: "Distinguish readable syntax, a defined expression, successful translation and a checked query."
---

`holds[copy]` looks like an ordinary lookup. What value does it have if nobody has
reserved that copy?

The [soundness theorem](/research/translator_soundness/theorem) starts with a successful
evaluation. A useful review asks how that premise gets established at the point where
the expression occurs.

## Read the enclosing expression

Compare these two fragments.

```spec
holds[copy] = reader
```

```spec
copy in holds implies holds[copy] = reader
```

The second says what the rule demands when a hold exists. It lets us ask whether
the translation respects the guard. If the encoding supplies a default reader for
absent keys and tests the equality unconditionally, it has changed the rule. Include
a case with an absent key alongside the usual cases for Ben and Ann.

## Follow the decisions

| Step | Evidence to inspect |
| --- | --- |
| Read the source | The parser's expression tree and source location |
| Resolve names and helpers | The expression after substitutions, including its binders |
| Apply a theorem | The derivation or the specific evaluation and translation premises |
| Construct a query | The declarations, domains, assumptions and goal |
| Run a solver | Which backend ran, with what scope and outcome |

A list of supported keywords is a poor substitute for this trace.
[Translate.thy](https://github.com/HardMax71/vowfox/blob/main/proofs/isabelle/Vowfox/semantics/Translate.thy)
has rules for particular combinations of constructors. An enclosing operation can
give a comprehension a useful translation even if the comprehension alone has none.

## Keep alternative encodings visible

An optional value needs a way to distinguish absence from a present value. A partial
relation needs a domain and a way to look up its values. An enumeration needs enough
constraints to exclude unintended values if the argument depends on exhaustiveness.
Showing that its named constants are distinct only rules out collisions.

A bounded search over sets can be useful on its own terms. Record its scope and
assumptions separately from a proof about a translated term. See
[the encoding reference](/pipelines/verification/encoding) for the concrete choices
and [the IR decision](/research/translator_soundness/ir-canonicalization) for how
to keep the input to each path visible.
