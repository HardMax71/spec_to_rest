---
title: "When a request happens twice"
description: "Retries, simultaneous checkouts and changing lists expose decisions a route alone can't make."
---

The scanner sends Ann's return. The library records it, but the reply never
reaches the scanner. The screen still says "Returning copy 7." Should the
librarian press the button again?

In the [active loan model](/research/convention_engine/output-examples), a return
is `DELETE /loans/7`. Try that request twice in a row. The first call can succeed
with `204` and the second can report `404`. The loan is gone either way.
[Idempotence](https://www.rfc-editor.org/rfc/rfc9110.html#section-9.2.2) concerns the intended effect of repeating
a request. The replies can differ.

## Whose loan does a retry end?

Now put a visit from Ben between the two attempts.

| At the desk | Effect on the loan under key 7 |
| --- | --- |
| Ann brings back copy 7. | Ann's loan ends. |
| Ben collects his reserved book. | Ben's loan begins. |
| The scanner retries Ann's return. | A deletion by copy number would end Ben's loan. |

The problem is the lifetime of the key. `7` identifies the same book throughout
the day. It identifies two different loans.

One design gives every loan its own number. Ann's scanner retries the deletion
of loan 81. Ben's loan 82 has a different address. Another keeps the copy number
in the path and makes the request conditional on a version of the loan, for
example with [`If-Match`](https://www.rfc-editor.org/rfc/rfc9110.html#section-13.1.1). The version must change when
a new loan starts, even if Ann immediately borrows the same book again.

If the branch uses `POST` for returns, a request identifier could let the desk
recognize a second attempt at the same return. We'd have to decide how long the
desk remembers the result, what happens when two attempts overlap and how to
handle a repeated identifier with a different barcode. Adding a header alone
doesn't answer those questions.

## Two desks see a free copy

Ann and Ben ask for copy 7 at the same time. Neither has a hold. Both desks
read the record before either writes it. The precondition for borrowing is true
for each reader at the moment the desk checks it.

A primary key on the active loans table gives the database a way to reject a
second insert under 7. In the copy model, two updates to an existing row can
both leave a perfectly valid row. To keep the second desk from promising the
book, we could make the write conditional on the copy still being free and the
hold still permitting the loan. The desk would have to check whether the write
succeeded before issuing the receipt.

A useful test saves both receipts and reads the final borrower. We'd accept
either winner. We'd reject two success replies even if the database shows one
borrower. This is the same distinction the
[monitor in the language survey](/research/spec_language_design/survey#p) exposed.

## What counts as one transfer?

Suppose the east branch sends three copies to the west branch. Both branches
keep a count of available copies. A request to transfer three needs more than
two branch numbers.

If we model counts as integers, the quantity must be positive, the two branches
must exist and be distinct, and the sender must have enough stock. Subtract
three at the east branch and add three at the west branch. Every other count,
every other field and the set of branches should stay the same. A rule that
checks only the total would let the service take a book from the wrong branch.

If the van takes a day to get there, the library may need a third count for
books in transit. Now dispatch and receipt are separate events. The desk might
create a transfer record and let the receiving branch confirm it later.
[`202 Accepted`](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.3.3) can acknowledge a request before
processing finishes. The branch still needs a way to discover the outcome.

The order of two input parameters can't tell us which of these workflows the
library follows. We'd ask the author to choose what a successful call means
before deciding which branch belongs in the path.

## Is an empty field a request to clear it?

A librarian corrects a shelf label. The form leaves out `held_for`. A second
form sends `"held_for": null`. The branch might mean "keep Ben's hold" in the
first case and "cancel it" in the second.

`Option[ReaderId]` describes two possible values on the stored copy. Editing
that copy can require three instructions. Leave the field alone, clear it, or
set it to a particular reader. We need to check which inputs the request
schema allows and whether the handler can still tell omission from an explicit
null after decoding. The distinction can disappear if the decoder supplies
the same default for both.

A separate operation for cancelling a hold would also give us a place to say
who may cancel it and whether the next reader should get a notice.

## What does "all my loans" mean?

Ben asks for his loans. The catalogue has 120 active loans and his first one
is number 73. If we take the first 50 loans and then filter by reader, his
first page is empty. Filtering first gives him a different answer.

Even with the right filter, pages can drift. Suppose the desk orders the
results by copy number and reads the first 50. Someone returns the first book
before the desk asks for the next 50. With an offset of 50 the desk skips the
book that moved into position 50.

For a live dashboard that may be acceptable. A librarian reconciling the
day's loans might need a snapshot. To judge a generated list endpoint we need
to know *when* the list should be complete as well as which records belong in it.

## A test for a new convention

Take a proposed default and write down two histories that end with the same
request. The simplest pair here ends with `DELETE /loans/7`. In one history
the desk is seeing Ann's first return. In the other it's seeing a late retry
after Ben has borrowed the book.

If the right answers differ, what lets the service tell the histories apart?
In this case a loan number, a version or a remembered request can carry the
missing information. We'd want to see that information in the contract before
trusting a generator to choose a retry policy.
