---
title: "Regeneration and ownership"
description: "Decide what happens to handwritten code and existing data when the specification changes."
---

The library adds reservations. Since the last build, a developer has also added campus
login, and several hundred readers have borrowed books. Running the generator again
needs to respect both kinds of work.

## Give each file an owner

A generated router is easier to review when it can be replaced in full. A hand-written
extension is easier to maintain when it has a stable registration point. A file that
contains both needs a rule for every edit, including a method that somebody renamed.

For the library, a campus login hook can be owned by the application. The route table
can be owned by the spec. The order of registration still matters. Try a custom route
that collides with a generated one and a middleware check that should cover both.
Resolve collisions deliberately before deploying the service.

A second test is to remove an operation. The old file might still be on disk. A diff
that lists only files written on this run cannot establish that the old endpoint has
disappeared. Compare against a clean generation too.

## A database has a history

Renaming `borrower` to `reader` looks a lot like dropping one column and adding another.
Only one interpretation keeps the existing values. A snapshot of the old schema helps
us describe the difference. It cannot tell us what the developer meant.

| Proposed edit | Evidence to ask for |
| --- | --- |
| Add a required reservation deadline | A value for existing reservations |
| Make a reader number unique | A query for readers with several loans |
| Remove a column | A decision about the old data and a tested recovery plan |

Recreating a dropped column restores its shape. The lost values need another source.
This is why the [migration workflow](/pipelines/migrations) deserves separate review
from the generated source diff.

## Adding another target

A new target has to answer the ownership questions too. Where does a user put login
code? How does the project find its previous schema? What happens to a test strategy a
developer customized? The first useful experiment is to generate two successive
versions of the same small service and carry real example data between them.
