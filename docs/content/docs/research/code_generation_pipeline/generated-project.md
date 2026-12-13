---
title: "What belongs in a generated project?"
description: "Start with the change a developer needs to make after the first build."
---

Imagine opening the library project for the first time. A librarian wants to find out who
borrowed copy 7. A developer wants to know why the answer was 404. What needs to be
in the directory for each of them to make progress?

## Follow a request

Start with the [loan model](/examples/library-loans.spec). The operation is called
`Lookup`. The HTTP client knows it as `GET /loans/7`. The database knows about the row
with `id = 7`. The useful property of the generated project is that a developer can trace
one question through all three representations.

```mermaid
flowchart TD
  O["Lookup a copy"] --> H["Route and response schema"]
  O --> M["Loan model and migration"]
  H --> A["Handler and service method"]
  M --> A
  H --> T["Contract test"]
  A --> T
```

An API description can explain the shape of the response. A migration can explain which
values the database accepts. A test can insert a loan, look it up, return the copy and
look it up again. Each supplies a different piece of the explanation.

## Make the first failure useful

There are several ways the lookup can fail. The process might be down. The process
might be up with no connection to the database. The database might be empty. Or the
borrow operation might never have written the loan.

That is why a useful starter project includes a way to run the database and migrations,
a readiness check, a small example and a record of what still needs work. It should be
possible to distinguish an empty database from an unfinished operation before reading
the compiler source.

## Decide what the developer owns

The library might put its campus identity middleware around every route. It needs a
place to keep that code when the next version of the spec adds `Reserve`. A good test
for the project structure is to install that middleware, regenerate, and see exactly
what changed.

Compare the concrete layouts for [Python](/targets/fastapi), [Go](/targets/chi) and
[TypeScript](/targets/express). [Template design](/research/code_generation_pipeline/templates)
asks where their shared decisions should live.
