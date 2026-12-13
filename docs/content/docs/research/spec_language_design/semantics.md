---
title: "What an operation means"
description: "Read a contract by comparing the library before and after a visit to the desk."
---

Ann returns copy 7. Ben has a hold on it. At the end of the day Ben's hold has vanished.
The library still has a perfectly plausible list of loans and reservations. How can we tell
that anything went wrong?

We need to know what the list looked like before Ann arrived.

## Two views of the library

A *state* is a snapshot of the facts the service remembers. In the
[library specification](/examples/library.spec), those facts are the catalogue, the
members, the loans and the holds. Here is one possible return. Ann is also borrowing
copy 8.

| State field | Before `Return(7)` | After `Return(7)` |
| --- | --- | --- |
| `copies` | 7, 8 | 7, 8 |
| `members` | Ann, Ben | Ann, Ben |
| `loans` | 7 to Ann, 8 to Ann | 8 to Ann |
| `holds` | 7 for Ben | 7 for Ben |

An *invariant* describes a single snapshot. For example, every loan must refer to a real
copy and a current member.

```spec
invariant validLoans:
  all c in loans | c in copies and loans[c] in members
```

An empty list of loans satisfies this rule. So does each column in the table. Deleting
all the holds would still leave every loan valid. A promise to keep Ben's hold has to
connect two snapshots.

## A contract relates the two states

```spec
operation Return {
  input: copy: CopyId
  requires:
    copy in loans
  ensures:
    loans' = loans - {copy}
    holds' = holds
    copies' = copies
    members' = members
}
```

`requires` tells us when the operation applies. `ensures` tells us what must be true
after a successful call. Each line here adds a condition on the same pair of snapshots.
Reading the lines as a sequence of instructions would give the wrong answer.

Inside `ensures`, `loans` and `pre(loans)` both name the loans before the call.
The prime in `loans'` selects the loans afterward. So `loans[copy]` still means Ann
even though copy 7 has just come back.

The first condition removes a key. We can check it by hand. Is copy 7 gone? Take the
remaining loans and put Ann's loan of copy 7 back. Do we recover *exactly* the loans
we started with? If copy 8 went missing too, the answer is no.

The last three equalities say what stays the same. This part of a contract is called
its *frame*. A language can infer a frame for whole fields the author leaves untouched.
When we change one entry in a field, we also need to know what happens to its neighbors.

The [formal semantics](https://github.com/HardMax71/vowfox/blob/main/proofs/isabelle/Vowfox/semantics/Semantics_Eval.thy)
keeps the two states together and chooses one when it evaluates a reference. Within each
state it distinguishes scalar values, the keys present in a relation, the values at
those keys and the fields of entities. Knowing which keys exist matters even when two
keys return the same value.

## Why counting loans isn't enough

Now consider the opposite operation. Ben borrows copy 7. The following two conditions
might look sufficient.

```spec
loans'[copy] = reader
#loans' = #loans + 1
```

Suppose Ann still has copy 8. The desk could record both 7 and 8 against Ben.
The new loan is correct and the count went from one to two. Ann's loan has quietly
changed hands.

The full update is shorter and stronger.

```spec
loans' = loans + {copy -> reader}
```

Here `+` keeps the other entries and sets the value at `copy`. It can replace an
existing value. The precondition `copy not in loans` is what makes this an insertion.
For a finite relation with at most one borrower per copy, one fresh key and the full
update together imply that the count grows by one.

## Asking about a collection

Look again at the table before the return. The domain `dom(loans)` contains two copies.
The range `ran(loans)` contains just Ann. Each is a set. That gives us several ways
to ask about availability.

| Expression | Question | Answer before the return |
| --- | --- | --- |
| `#dom(loans)` | How many copies are out? | 2 |
| `copies minus dom(loans)` | Which copies are in? | None |
| `dom(loans) intersect dom(holds)` | Which borrowed copies have holds? | 7 |
| `dom(loans) union dom(holds)` | Which copies have a loan or a hold? | 7 and 8 |
| `ran(loans) subset members` | Is every borrower a member? | Yes |

A comprehension selects the elements that meet a condition. With `reader` set to Ann,
`{ c in loans | loans[c] = reader }` selects copies 7 and 8. The binder ranges over
keys. To ask about the people themselves, range over `ran(loans)`.

Quantifiers turn those selections into questions with yes or no answers.

```spec
all c in loans | loans[c] in members
some c in loans | loans[c] = reader
no c in holds | holds[c] = reader
```

`all` checks every element. `some` and `exists` ask for at least one match. `no`
rules out any match. With an empty collection, `all` and `no` are true and `some`
is false. That's why "all books in the reply are on loan to Ann" admits an empty
reply even when Ann has two books.

A typed binding such as `all b: Branch | ...` asks about every instance of that type.
A binding such as `all b in open_branches | ...` asks only about the chosen collection.
If we need a value instead of a truth value, `the c in loans | loans[c] = reader`
asks for the unique match. We have no right to use it for Ann. She has two.

Some questions concern whole groups. `^copies` is the *powerset*, the set of all
subsets of the catalogue. For copies 7 and 8 it contains the empty set, each singleton
and the pair. A rule about every possible shipment could range over those groups.
Adding one more copy doubles the number of groups a search might have to consider.

## Which branches can exchange books?

Suppose a van runs from West to Central and another from Central to East.
There is no direct service from West to East. A book can still get there.
The [transfer example](/examples/library-transfers.spec) calls the set of
destinations `closure(routes, first)`. It includes every branch at the end of
a path of **one or more** legs.

West appears in its own result only if a route leads back to it. Adding a
return service from East makes that possible. An island with no incoming
routes stays outside the result in both cases. This question uses a single
timetable. To ask whether the book actually leaves West while the timetable
changes, we need a history.

## Which histories count?

A history, or *trace*, joins calls so that one call's final state becomes the next
call's starting state. For the library we choose a catalogue and members up front
and begin with no loans or holds. An entirely empty state would make it impossible
to borrow anything. A service with a scalar such as a loan limit would need a starting
value for that limit too.

To check that `Return` preserves an invariant we can start with *any* state satisfying
the invariants and the precondition. That can include states no sequence of calls from
our starting point could reach. If a counterexample looks impossible, ask which earlier
call could have produced it. Sometimes the answer reveals a missing invariant.

A contract can also permit more than one next state. Suppose Ben requests a title and
the library can lend either of two copies. A test should accept either eligible copy.
If every copy is out, requiring an eligible result won't conjure one up. We need to
decide when the operation is available and what to tell Ben if it isn't.

The same issue comes up with time. A rule that refers to `now()` needs an agreement
about when the desk reads the clock. For a hold that expires at noon, does a request
at exactly noon count? Even a clock that never goes backwards wouldn't answer that
question. The author has to choose the boundary and
[write it unambiguously](/research/spec_language_design/grammar). One reading per
operation keeps the answer the same while the request runs. The
[clock contract](/spec-language#operation-time) leaves the ordering of separate
requests to the service.
