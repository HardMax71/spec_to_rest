# Review a policy change

A booking desk used to approve requests for one or two places. From Monday it wants to approve only one place at a time. What happens to a request for two places that came in on Friday?

## Compare the same cases

The [booking comparison](migrations.md#review-a-policy-change) applies both versions to the same cases. Assume each approval or reply refers to the current quote.

| Case | What changes on Monday? |
| --- | --- |
| One place, awaiting approval | Nothing. Both rules request a reservation. |
| Two places, awaiting approval | The desk used to request a reservation. Now it refuses approval. |
| Two places already requested, carrier accepts after a timeout | Nothing. Both rules send the customer a quote. |

If Friday's request is still awaiting approval, applying the new rule on Monday blocks it. The policy owner decides which requests keep the old terms. Record that choice and ask for an example on each side of the changeover.

## Can we keep existing records?

A library starts allowing one renewal per loan. Old records have no renewal count. The library decides to start those loans at zero renewals and keep the original book and loan period.

A **migration** describes how to translate the old records. The [library check](migrations.md#migrations) asks whether every old decision still has the same effect after translation. For instance, returning the right book must still close the loan and request that the book go back on the shelf.

The report says `REVIEW` even though the old decisions still work. Renewal is a new choice. Ask what should happen on the first renewal and on a second attempt. Checking the translation leaves the actual loan records untouched.

## Before you approve the change

- Which cases start under the new rule? Which keep their original terms?
- What happens to work already requested, including replies still on the way?
- Who will handle cases the new rule refuses?
- Has someone tried the change on copies of open cases and checked the results?

If any answer is missing, record it as an open question. [Read what a comparison covers](preservation.md) before relying on its result.
