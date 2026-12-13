---
title: "Test quality"
description: "Measure which wrong behaviors the suite can distinguish."
---

A suite runs a thousand successful loans. Did it ever try to lend a copy to someone
without a card? Did it ever try a second copy while the first was still out?

## Count different things separately

Take `reader in members`. There are several opportunities to lose the rule on the
way to a test.

| Question | Useful evidence |
| --- | --- |
| Could we translate the clause? | An assertion or a reason for skipping it |
| Did the test reach it? | A trace showing the branch and its inputs |
| Did the check discriminate? | A failure when a nonmember borrows |
| Could a person reproduce it? | A small history with a known starting state |

An unsupported clause and an assertion that never ran can both leave a green result.
Record both. Count the number of meaningful attempts too. A generator that samples
arbitrary reader numbers may spend nearly all its time producing invalid requests.

## Change the service on purpose

Make a copy of the service and remove the membership check. Keep the tests unchanged.
If the suite fails for Cy, investigate whether it failed for the reason we intended.
A process that refused to start tells us little about the membership rule.

Try a second change that erases every other loan. This one requires at least two
copies, an observation of the untouched copy, and a way to distinguish a missing loan
from a setup failure. It probes a different weakness.

[Mutation testing](/pipelines/mutation-testing) automates variations of this experiment.
Some changes are equivalent over the allowed inputs. Others are excluded or never
exercised. A useful score names its denominator and keeps those cases visible.

## Spend the next minute well

If most inputs are rejected, improve the generator. If every history is one call long,
try a stateful strategy. If every failure takes a hundred steps to explain, improve
shrinking and reset. More samples help only after the test can reach and recognize
the behavior we care about.
