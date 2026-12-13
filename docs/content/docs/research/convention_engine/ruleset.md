---
title: "Choosing an HTTP method"
description: "What the shape of an operation tells us about reads, writes and the promises an HTTP method makes."
---

Imagine a developer renames `ReturnCopy` to `CheckIn`. Should the request change?
Probably not. Now imagine the developer changes what the operation does. Instead
of ending the loan, it renews it for another week. We'd certainly want to review
a route that still says `DELETE`.

Start with what the operation changes
before looking at its name.

## Is the caller asking to change anything?

A reader looks up a copy. Here `copies` holds the library's records, one per
physical book. The first line under `ensures` names the result. The next two
say what stays the same.

```spec
ensures:
  item = copies[copy]
  copies' = copies
  members' = members
```

`GET /copies/7` is a natural choice. Someone can follow a link to that page without
borrowing the book. If visiting the page also placed a hold, a preview fetched by
a messaging app could put someone in the queue.

HTTP calls a method [safe](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.1) when the client isn't asking
for a change. The server may still log a visit. That's a distinction we can lose
if we just count writes. Think of a service that records every time a reader
looks up a book. Is the counter there to help the library plan its budget, or
does the reader spend one of a limited number of views?

The [shortener example](/research/spec_language_design/worked-examples#can-looking-something-up-change-it)
poses exactly this problem. Resolving a link increments a counter. The author
explicitly chooses `GET` for the redirect. To judge that choice, we'd need to
know what the counter means to the caller.

## What counts as a new resource?

The desk can represent a loan by an entry keyed by copy number. To lend copy 7 to
Ann, it adds a loan where there wasn't one before.

```spec
requires:
  copy not in loans
ensures:
  loans' = pre(loans) + {copy -> loan}
```

This excerpt gives us two pieces of evidence. The key must be free, and the new
relation contains the loan at that key. The update alone would also allow an
overwrite. Taking the two together, we have a good reason to propose
`POST /loans` and [`201 Created`](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.3.2).

A reservation makes the choice harder. The new hold belongs to copy 7. We might
post it to `/holds` and put the copy number in the request body. We might also
post to `/copies/7/holds`. Both can add the same entry. To prefer the second we'd
want evidence that clients identify a hold through its parent copy. A reference
to a copy somewhere in the record is weak evidence. The hold refers to a reader
too.

## Replace, edit or remove?

When a branch corrects the shelf location on a copy, it expects the borrower
and any hold to survive. [`PATCH`](https://www.rfc-editor.org/rfc/rfc5789.html#section-2) lets a client send a
set of changes. [`PUT`](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.3.4) asks the server to create or
replace the state of the resource at the given address.

A record update makes the author's intent fairly easy to read.

```spec
item = pre(copies)[copy] with { borrower = none }
```

On return, this keeps every other field, including `held_for`. A partial update
is a reasonable first guess. Counting fields can help us spot a possible full
replacement, but even a rule that mentions every field might just copy some
values from the old record. What matters for `PUT` is what the client supplies
and what the server promises to replace.

In a list of active loans, the same visit to the desk looks different.

```spec
loans' = loans - {copy}
copy not in loans'
```

The first line specifies the whole result. The second spells out a consequence.
It also gives a pattern matcher an easy way to spot a deletion. A good test of
a convention is to remove a logically redundant line and see whether the proposed
interface changes. We'll try that in the [worked comparison](/research/convention_engine/output-examples).

## When several rules fit

Suppose a van delivers twenty books to another branch. Checking them in might
create a delivery record, change the status of each copy and remove twenty loans.
The number of records that changed won't tell us whether the driver submitted
one delivery or twenty independent returns.

We can make the choice repeatable by giving the rules an order. A named transition
gives us a reason to keep the action visible. A recognized deletion or creation
takes priority over the clue that an input is a collection. In a read, several
optional filters can suggest a search without changing the method. The
[decision table](/design/convention-engine#operation-classification-m1-m10)
gives the exact order and the patterns the classifier recognizes.

A fixed order lets us explain why the engine picked a particular method. The next
question is whether the resulting routes work *together*. Three individually
reasonable suggestions for the library can give the scanner three indistinguishable
requests.

## What should a refusal look like?

Ann tries to borrow a copy that Ben has reserved. The condition that stops her
helps explain the refusal, but it doesn't choose the entire response.

| What the desk learns | One possible response | What the client can do |
| --- | --- | --- |
| The branch has no copy 7. | [`404 Not Found`](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.5) | Check the barcode. |
| Copy 7 is on hold for someone else. | [`409 Conflict`](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.10) | Try another copy. |
| The request is well formed but asks for a negative renewal period. | [`422 Unprocessable Content`](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.5.21) | Correct the period. |

These are choices for a branch API. If both the copy and the reader are unknown,
which problem should the scanner display first? Reordering two lines of `requires`
leaves the set of valid checkouts unchanged. It would be surprising if that edit
also changed the public error policy.

To evaluate a proposed mapping, we'd try requests that break two conditions at
once, compare the replies and check that a refusal leaves the loans and holds
untouched. The [two versions of the library](/research/convention_engine/output-examples)
give us concrete requests to start with.
