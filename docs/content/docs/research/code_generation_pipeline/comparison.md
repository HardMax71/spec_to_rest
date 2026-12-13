---
title: "Comparing generators"
description: "Choose a starting point by asking what the library already knows and what it needs to keep in sync."
---

Three teams can build the same loans endpoint from very different starting points.

## We already have the HTTP contract

A mobile client depends on the existing path, status codes and JSON shapes.
[OpenAPI Generator](https://openapi-generator.tech/) can use that description to produce
clients and server scaffolding. Inspect the specific generator's options. The
[Spring generator](https://openapi-generator.tech/docs/generators/spring/), for example,
has choices about interfaces and delegation. Tests, packaging and server behavior depend
on the selected target and templates.

A generated client is useful even if the server is entirely handwritten. It also makes
a mismatch painful. If the schema asks for a borrower and the handler expects two other
fields, a perfectly generated client can still send an unusable request.

## We already know the entities

A library with an inventory of books, branches and readers may want to get an application
running while it works out lending policy. [JHipster's domain language](https://www.jhipster.tech/jdl/getting-started/)
lets a team describe entities, relationships and application options.
[Prisma Client](https://www.prisma.io/docs/orm/prisma-client) gives a JavaScript or
TypeScript team an API for interacting with its data model. Those are different
deliverables. Compare the work left in the application after generation.

## We already know the rule

The library has agreed that Ben gets the next loan after Ann returns copy 7.
[Smithy resources and operations](https://smithy.io/2.0/spec/service-types.html#resource)
can describe interfaces for that service. We also want to preserve the
additional obligation connecting two calls. A later `Borrow` has to consult the hold
that survived `Return`.

A fair comparison would implement the same change in each project. Switch from priority
to notification, regenerate, and record which artifacts change, which handwritten files
need edits, and which test first distinguishes the policies. Count a stub as work still
to do. The [deployment guides](/targets/fastapi) give a concrete place to start.
