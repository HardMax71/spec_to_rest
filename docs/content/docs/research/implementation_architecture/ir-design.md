---
title: "One representation of the rule"
description: "How to keep the parser, solver and code generators talking about the same expression."
---

In `holds[copy] = reader`, is `reader` a parameter, a name in a record or just a
string? Each downstream tool needs to give the same answer. Reconstructing the meaning
from source text at every stage would multiply the opportunities to disagree.

## Keep the expression, carry its location

A useful intermediate representation (IR) has a node for equality with two children.
The first is an index into `holds` by `copy`. The second refers to `reader`. We also
want to know where the author wrote each part, so a failed translation can point to
the offending lookup.

```mermaid
flowchart TD
  E["Equality"] --> I["Index"]
  E --> R["reader"]
  I --> H["holds"]
  I --> C["copy"]
```

The tree alone cannot establish that `copy` has the right type or that the map contains
it. Preserve those questions for checks that know the declarations and surrounding
conditions. A precise shape makes those checks easier to write.

## Keep the proof close to the data

One risk in using a proof assistant is that a handwritten copy of the proof's input
language drifts away from the compiler. An alternative is to define the expression
constructors with the proof and export them for use by the compiler.
[The Isabelle definitions](https://github.com/HardMax71/vowfox/blob/main/proofs/isabelle/Vowfox/core/IR.thy)
show what that looks like. The [translation theorem](/research/translator_soundness/theorem)
explains exactly what sharing the representation buys us.

Generated types can have awkward field names. Keep readable accessors close to the
definition. Avoid catch-all matches where a new case should force a decision. For
interchange, [explicit codecs](https://github.com/HardMax71/vowfox/blob/main/modules/ir/src/main/scala/vowfox/ir/Serialize.scala)
give us a place to test field order and backwards compatibility.

## Keep target choices separate

An HTTP path belongs to a later decision about how to expose the operation. Attaching
a single framework's route to the meaning of equality would make it harder to reuse
the model for another target. Carry the original input alongside the derived choices.
Then [test the two stages separately](/research/implementation_architecture/compiler-testing).
