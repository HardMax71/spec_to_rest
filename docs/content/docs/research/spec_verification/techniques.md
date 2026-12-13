---
title: "How to ask the solver"
description: "Turn consistency, availability and preservation into separate searches."
---

The library has a counter for available study rooms. Can a checkout make it negative?
The [counter example](/playground?example=broken_decrement&mode=verify) calls the
counter `clicks` and the operation `Decrement`. We can examine it without any database
or HTTP conventions.

## Write down what can vary

Let $s$ be the state before an operation, $x$ its inputs and $t$ the result, including
the new state. Write $I(s)$ for the invariants, $P(s,x)$ for the preconditions and
$Q(s,x,t)$ for the postconditions. Include in $Q$ the fields that must stay unchanged.
Use $I(t)$ for the invariants on the resulting state.

| Question | What the solver should look for |
| --- | --- |
| Is the state consistent? | A state satisfying $I(s)$ |
| Could the operation be enabled? | A state and input satisfying $I(s) \land P(s,x)$ |
| Does every admitted call have a result? | A call satisfying $I(s) \land P(s,x)$ for which no $t$ satisfies $Q(s,x,t)$ |
| Can an operation break a rule? | A witness to $I(s) \land P(s,x) \land Q(s,x,t) \land \neg I(t)$ |

In the first two rows, finding a witness is good news. In the last two it identifies a
problem. The third row is especially demanding. Finding *one* workable input and result
falls short of establishing that every allowed input has one.

## Read the direction of the answer

For `Decrement` the invariant is $s \ge 0$, the precondition is true, and the update is
$t = s - 1$. The last query has a solution. Choose $s = 0$ and $t = -1$.
A solver reports the formula as satisfiable. The operation has failed its preservation
check. Add $s > 0$ to the precondition and no integer solution remains.

The distinction explains why a tool may invert the solver status when reporting a
verdict. See [the report format](/pipelines/verification/diagnostics) before interpreting
a raw value in automation. The outcome of a whole run has two dimensions.

| What happened | Did every check finish with an answer? | Did the contract pass? |
| --- | --- | --- |
| The solver found a counterexample and decided every other query | Yes | No |
| The solver found a counterexample and timed out on a different query | No | No |
| The solver timed out and no query found a violation | No | Unknown |
| The translator skipped the only query | No | Unknown |
| Every query passed within its stated scope | Yes | Yes |

Knowing that a rule is broken and knowing which other rules remain unchecked
are both useful. A reporting format should preserve both facts.

## Choose a search space

A solver that reasons about mathematical integers can rule out a negative result for
all positive inputs in this example. For a relation between readers and copies we might
instead ask for a small instance within a scope. Finding no such instance leaves larger
ones open. Both conclusions depend on how the source expressions were translated.

To ask whether Ben *eventually* gets the book we need a starting state, possible steps
and assumptions about what the desk and readers will do. One snapshot where Ben has
the book cannot settle it. [Compare the tools](/research/spec_verification/comparison).
