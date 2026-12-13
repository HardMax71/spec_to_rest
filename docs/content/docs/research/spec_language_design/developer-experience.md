---
title: "Explaining a broken rule"
description: "How a diagnostic can help an author tell a typo, an impossible request and a missing promise apart."
---

The library lends a book to Cy. Cy isn't a member. Where should a developer look first?

If the specification says `reader in member`, a pointer to the misspelled name is
enough. If someone deleted the membership check altogether, every remaining word may
be correct. We'd like the compiler to show a visit to the desk that the author never
meant to allow.

Try the following changes to the [library specification](/examples/library.spec)
one at a time. Start from the original each time.

## A name nobody defined

Change `members` to `member` in the requirements for `Borrow`. There's no such state
field, input or local name. A useful error underlines `member` and tells us which
names we can see there. Checking a history of loans would add nothing.

Some questions about a specification can be answered just by reading its structure.
They're good candidates for feedback while someone types.

| What the author wrote | What the editor can point out |
| --- | --- |
| `open and 5` | The literal `5` can't serve as a condition. |
| `reader in member` | No binding introduces `member` here. |
| A lookup with an output and no `ensures` | What determines the answer? |
| Two operations with matching inputs, outputs and requirements | Did one start as a copy of the other? |
| A `Loan` entity nothing refers to | Did the author mean to use it in the state? |
| Two predicates that call each other | Expanding the definitions would go round in circles. |
| A lookup that returns a reader ID with status `204` | Where will the client find the answer? |

Some of these deserve warnings. Two operations can take the same inputs under the
same conditions and still do different things. Comparing the structure of the
conditions can spot a likely copy. It can't establish that two differently written
rules mean the same thing.

The [structural lint reference](/spec-language#structural-lints) lists the codes and
severities. A warning on its own lets the author continue. There are also errors
outside that list, such as a malformed declaration, a conflicting route or an
unknown security scheme.

## A request nobody can make

Put both of these conditions in the same `requires` clause of `Borrow`.

```spec
copy in loans
copy not in loans
```

Every line makes sense on its own. Together they rule out every possible checkout.
No example of a successful call exists, so asking the solver for one won't help.

Instead we can ask which assertions are enough to cause the contradiction. A solver
calls such a set an *unsatisfiable core*. For this edit, verification with
`--explain` points to the two conditions above. In general a core can include more
assertions than strictly necessary. Showing their locations lets us read them together.

The scope of a contradiction matters. If one invariant requires an outstanding loan
and another forbids all loans, the entire library is impossible. If `Reserve` requires
a loan to a nonmember, the request makes sense in isolation but conflicts with
`validLoans`. Other operations may still be usable.

## A request nobody meant to allow

Now remove just `reader in members` from `Borrow`. Keep the invariant that every loan
must name a member.

Unlike the contradictory requirements, this mistake has a witness. Here's a small
one using the readers from the [survey](/research/spec_language_design/survey).

| Before | Request | After |
| --- | --- | --- |
| Copy 7 is free, with no hold. Ann and Ben are the only members. | Lend 7 to Cy. | Copy 7 is on loan to Cy. Membership hasn't changed. |

Every remaining requirement is true and the update follows the contract. The new
state breaks `validLoans`. This is a *counterexample* to the claim that `Borrow`
preserves the invariant. A solver may use different numbers or a larger catalogue.
The important facts are the free copy and the borrower missing from the membership list.

A useful explanation puts the operation beside the invariant and shows what changed.
It should also leave the policy decision to the author. Perhaps the library meant
to allow guests. In that case the invariant needs another look.

## When the checks agree with the wrong policy

Remove the reservation condition instead. Both libraries in the
[worked example](/research/spec_language_design/worked-examples) satisfy the same
invariants. A successful check has no way to tell us which library we meant.

One useful review tool would show the shortest sequence of requests on which two
versions disagree. We'd want to see Ann borrow a copy, Ben reserve it and Ann
return it. The next request is the one to highlight. Ann asks for the book again.
A librarian can judge the two answers without reading the whole specification.

## When the checker can't answer

A search might run out of time, a translation might leave out an expression, or a
check might fall outside the part of the translation whose correctness we can justify.
A solver can also fail to start. None of those outcomes tells us whether Cy can
borrow a book.

The report should identify the exact question left open. More time might help a slow
search. It won't help with a missing translation. A skipped check on `Return` still
matters even if every check on `Borrow` passed. See the
[verification diagnostics](/pipelines/verification/diagnostics) for counterexamples,
optional explanations and machine-readable reports, and the [CLI reference](/cli#exit-codes)
for exit codes.

## Would the explanation help someone fix the rule?

The [playground](/playground) gives us a place to try these edits. In an editor we'd
want a quick link from a name to its declaration, and from a failed check to both
sides of the conflict. A short explanation should let the author predict the next
request that would go wrong.

We could test that with two groups of readers. Give both the same broken library.
Show one group only the failed condition and the other the condition together with a
concrete checkout. Ask each group to repair the policy. Then try two calls they
haven't seen. A member must still be able to borrow a free book, and a guest must
be turned away. A repair that prevents everyone from borrowing would hide the
original failure and fail the first test.
