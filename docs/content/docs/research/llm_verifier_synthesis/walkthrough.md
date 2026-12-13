---
title: "Two implementations of Borrow"
description: "A single change to a map update can erase every other loan. Try it in Dafny."
---

Ann wants copy 7. Ben already has copy 8. After the loan, the desk should be able to
look up either reader. What would let us catch a program that remembers only Ann?

## Start with the spec

In [library-loans.spec](/examples/library-loans.spec), one line describes the whole
map after a successful call.

```spec
loans' = pre(loans) + {copy -> loan}
```

The new loan goes under the copy number. The old map supplies all the other entries.
By contrast, `loans'[copy] = loan` alone would allow the rest to disappear.

## Inspect the obligation

Open [the Dafny translation](/playground?example=library-loans&mode=dafny) and run it.
Here is the part of the method that fixes the result and the state change.

```text
  ensures loan.id == copy
  ensures loan.borrower == reader
  ensures st.loans == old(st.loans)[copy := loan]
  ensures st.members == old(st.members)
  ensures st.copies == old(st.copies)
  ensures ServiceStateInv(st)
```

The full declaration allows the method to modify `st`. Before it runs, the state must
satisfy its invariant. Both identifiers must be valid, the copy and reader must exist,
and the copy must have no current loan. The method can rely on those conditions.
A caller has to establish them.

## Try it yourself

Download [borrow.dfy](/examples/borrow.dfy). It contains the generated declarations
through `Borrow`, with this hand-written body. We left out the other operations to
keep their empty bodies out of the result.

```text
loan := Loan(copy, reader);
st.loans := st.loans[copy := loan];
```

Run `dafny verify borrow.dfy`. With Dafny 4.11.0 the file gives six verified and zero
errors. These counts include supporting declarations. They count verification work,
not library operations.

Now change the second line to start with an empty map.

```text
st.loans := map[][copy := loan];
```

The same run gives five verified and one error. Dafny points to the equality with
`old(st.loans)[copy := loan]`. It doesn't need us to suggest Ben. We can use his
loan to explain the failure.

| Starting loans | Expected after Ann borrows 7 | Starting from an empty map |
| --- | --- | --- |
| None | 7 belongs to Ann | 7 belongs to Ann |
| 8 belongs to Ben | 7 belongs to Ann, 8 to Ben | 7 belongs to Ann |

The second row is a useful regression test for the service too. A correct map update
could still be followed by a database write that replaces the entire table.
[What survives compilation?](/research/llm_verifier_synthesis/dafny#what-survives-compilation)
