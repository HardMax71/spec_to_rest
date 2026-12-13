---
title: "What can go wrong in a spec?"
description: "Four ways to write a plausible rule that fails before anyone builds a service."
---

The librarian says every active loan has a member as its borrower. We check the database
and find no exceptions. Then we learn there are no loans.

That result tells us something true. It tells us very little about whether anyone can
borrow a book. To review a spec, ask several smaller questions.

## Is any state possible?

Imagine two rules. Every copy number must be positive. Every copy number must be
negative. Can both hold? Yes, if the catalogue is empty. Add a third rule requiring
at least one copy and there is no solution.

The third rule supplies a *witness*, a copy to which the other two rules apply. When
you expect a contradiction and the solver finds a model, inspect the sizes of the sets
in that model. Try the experiment again with one member and one copy.

## Can the desk accept a request?

Suppose `Reserve` requires both `copy in loans` and `copy not in loans`. Those two
conditions already conflict. Now try something subtler. Require that a loan exists
and its borrower is a nonmember. That is a possible entry in a map until we add the
invariant that every borrower is a member.

Check the preconditions alone, then check them together with the invariants. Even a
successful second check leaves a question. Can a library starting with an empty loan
book reach the state the solver picked?

## Is a result possible?

Require that after `Return` there is no loan for copy 7. Also require the entire loan
map to stay unchanged. Start with a valid loan for 7. No result can meet both promises.

An inconsistent promise is surprisingly easy to miss. If there are no allowed results,
there are no allowed results that violate an invariant either. This is called a
*vacuous* success.

## Does every allowed result keep the rules?

A loan desk can also make too few promises. Remove `reader in members` from `Borrow`.
A nonmember can now ask for a loan, and the specified update puts that reader in the map.
The resulting state breaks the membership rule.

Try a smaller [counterexample](/playground?example=broken_decrement&mode=verify) and
follow [the solver questions](/research/spec_verification/techniques).
