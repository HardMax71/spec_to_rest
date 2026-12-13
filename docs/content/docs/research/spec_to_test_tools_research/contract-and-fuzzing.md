---
title: "Contracts and fuzzing"
description: "What a consumer example, an API schema and a request sequence each reveal."
---

A checkout terminal expects a successful lookup to include the borrower. A reporting
client depends only on the copy number. Removing the borrower could leave one client
working and the other unusable.

## Start with the consumer

[Pact](https://docs.pact.io/getting_started/how_pact_works) lets a consumer record the
interaction it needs. During provider verification, set up the promised starting state,
such as "copy 7 is on loan to Ann", then replay the request. The
[matching rules](https://docs.pact.io/getting_started/matching) determine how response
status, headers and body are compared. Requiring a string for the borrower and requiring
the value `Ann` test different promises.

Keep the verification result tied to the consumer and provider versions. A result for
last week's provider is weak evidence about the one being deployed today.

## Start with the description

[Dredd](https://dredd.org/en/latest/how-it-works.html#choosing-http-transactions)
illustrates turning documented examples into HTTP transactions. Selection depends on
the description format. For API Blueprint it takes the first response for a request.
For OpenAPI 2 it selects successful responses by default. Hooks can change the setup
and selection. The [project repository](https://github.com/apiaryio/dredd) is archived,
so treat this as a design to study.

[Schemathesis](https://schemathesis.io/) can generate additional inputs from a schema.
Try valid boundary values as well as invalid ones. A provider returning 500 for an
unexpected copy number is useful evidence even if the contract says nothing about
reservation policy.

## Start with dependencies between calls

[RESTler](https://www.microsoft.com/en-us/research/publication/restler-stateful-rest-api-fuzzing/)
explores request sequences using dependencies between producers and consumers of
values. A call that creates a record can supply the ID for a later request. The
[search configuration](https://github.com/microsoft/restler-fuzzer/blob/main/docs/user-guide/Fuzzing.md)
affects which sequences run. Count successful requests separately from attempts.

Now consider a service that always lends to the first person at the desk. A valid
schema, a satisfied reporting client and a long run without crashes can all coexist
with a broken priority rule. Keep the [reservation history](/research/test_generation/strategy)
as an independent test of that rule.
