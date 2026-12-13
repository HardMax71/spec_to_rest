---
title: "When to override a default"
description: "Give checkout, reservation and return distinct routes while keeping the rules for lending a book in one place."
---

The library's scanner has three buttons. A librarian presses one to lend a book,
one to place a hold and one to take a return. In the [copy model](/research/convention_engine/output-examples)
all three buttons would send `PATCH /copies/7`. Even the request bodies for a loan
and a hold would give the desk the same two numbers.

We need a way to send the librarian's choice along with the numbers.

## Give each button a destination

The branch wants to keep `GET /copies/7` for looking up a copy. We can leave
`Lookup` alone and name the other three routes in the
[copy specification's](/examples/library-copies.spec) `conventions` block.

```spec
conventions {
  Borrow.http_method = "POST"
  Borrow.http_path = "/copies/{copy}/loans"
  Borrow.http_status_success = 201

  Reserve.http_method = "POST"
  Reserve.http_path = "/copies/{copy}/holds"
  Reserve.http_status_success = 201

  ReturnCopy.http_method = "POST"
  ReturnCopy.http_path = "/copies/{copy}/return"
}
```

Read `{copy}` as a reference to the operation's input. When Ben asks to reserve
copy 7, the scanner puts 7 in the path. The other input, Ben's reader number,
travels in the body. Here's the request the FastAPI route expects.

```http
POST /copies/7/holds HTTP/1.1
Host: desk.example
Content-Type: application/json
Content-Length: 12

{"reader":2}
```

To collect the book, Ben can use the same card and barcode. The request now goes
to `/copies/7/loans`. A return needs only the barcode.

Why choose `201` for the first two? The branch treats a new loan and a new hold
as things it creates. It treats the return as an action on the copy, so the
ordinary `200` works for the updated record. A branch that issues a numbered
return receipt might choose to create a receipt instead.

Changing the method alone wouldn't settle this. All three calls would still
share a path, and the original classification still matters to the default
success status. Review the method, path and reply together.

## Keep the client's promise in view

A kiosk that displays a green light after checkout might be happy with
[`204 No Content`](https://www.rfc-editor.org/rfc/rfc9110.html#section-15.3.5). The desk software also prints a
receipt. It needs the updated copy record. A `204` response can't carry that
record in its body, even if `Borrow` declares it as an output.

An override can also change where a client looks for a value. In the
[redirect example](/research/spec_language_design/worked-examples#can-looking-something-up-change-it),
the browser follows the URL in the `Location` header. Returning the same URL
in a JSON field would give someone reading the reply the same information, but
their browser wouldn't follow it as a redirect.

A useful review starts with the client. Can the scanner still send every required
input? Can the printer still find every value it needs? Does each request reach
exactly one operation? Checking the spelling of an override answers only part of
that last question.

## Keep the storage choice independent

One branch already has a table called `branch_copies`. It also wants to find
all the books held for a reader without indexing thousands of empty entries.
For PostgreSQL we can try these additional rules in the same block.

```spec
Copy.db_table = "branch_copies"
Copy.partial_index "held_for" = "held_for IS NOT NULL"
```

The qualifier in quotes picks the column. The condition on the right selects
which rows enter the index. The index can make looking up Ben's holds cheaper.
It doesn't decide whether Ben can reserve another book. That decision belongs
to `Reserve`.

A change to the table name also needs a plan for the rows the branch already
has. Generating a schema for an empty database can't tell us whether the old
loans survived a [migration](/pipelines/migrations).

## What should two branches share?

The loan and copy examples both require a positive `ReaderId`. Under the
[proposed import design](/research/spec_language_design/grammar#sharing-declarations-across-files),
they could import that definition from `shared.spec`. They could still use
different table names, accept different scanner requests and set different
priorities for holds.

A good test for that separation is to change one thing at a time.

1. Rename the table at one branch. Compare its routes before and after the edit.
   The other branch's schema should also stay put.
2. Keep the table and routes fixed. Change who may borrow a reserved copy.
   Replay Ann's checkout to see whether the service now follows the new rule.
3. Tighten the shared definition of a reader number. Try a number that used to
   be valid at both branches. Both should now reject it.

The [override reference](/spec-language#convention-overrides) lists the available
settings and how to qualify them. The harder choices come when every setting
looks reasonable and the scanner still gives the wrong answer. Consider
[what happens when it sends a return twice](/research/convention_engine/edge-cases).
