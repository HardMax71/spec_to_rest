---
title: "Cost and trust"
description: "What a synthesis attempt spends, what leaves the machine and what needs independent review."
---

Suppose a developer sends one operation to a model. The invoice may cover the method
declaration, the definitions of the state and its types, examples, the candidate and a
second request containing the failed proof. Counting operations alone tells us very little.

## Count the attempts

For each request, multiply the input and output token counts by their respective rates,
using the same units. Add the costs across requests, including malformed answers and
retries. Keep the provider's recorded usage separate from local estimates. An unfamiliar
model name can mean the tool has no price for the request.

A budget checked after each answer can stop the *next* call. It cannot retract the last
one. To bound exposure before sending a request we need a reliable price, a bound
on input and output size, and a reservation for outstanding work. Compare the [request estimate](/synth/cli#limits)
with the final bill. Use provider-side limits where appropriate.

## Check the data boundary

The loan declaration reveals how the library represents readers, checks membership
and gives priority. The provider may also receive verifier messages and examples.
Use synthetic records. Review the rendered prompt and the provider arrangement before
sending anything outside the organization. Inspect cached files before sharing a
checkout. A cache entry can contain source code even when it contains no credentials.

## Check the proof boundary

An implementation can satisfy `loan.borrower == reader` when someone has supplied
another person's reader number. Authentication has to connect the caller to that
number. Authorization may allow a librarian to act on behalf of someone else.
Write down which part of the service establishes each assumption.

Review helpers, external calls and proof assumptions before compiling a candidate.
The [Dafny reference](https://dafny.org/v4.11.0/DafnyRef/DafnyRef) explains the
effect of assumptions on a proof. A successful verification does not isolate a build
process, protect credentials or authorize deployment.

For cached code, keep enough information to reproduce the result. A change to a helper,
the meaning of a refinement or the verifier can matter even if the operation has the
same text. Recheck in the intended environment before relying on an old result.
See [synthesis options and cache behavior](/synth/cli).
