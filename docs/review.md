# Describe a rule

Start with one decision someone makes at work. Write down what they need to know and what you want them to do. A colleague should be able to work through your examples without asking you to interpret the rule.

## Replace an ambiguous instruction

"Handle small refunds automatically" leaves two questions open. How small is small? What if an item fails inspection?

Here is a version the returns desk can use.

> When a claim opens, record the refund amount and the approval limit in effect that day. Decline the claim if inspection fails. If it passes, request payment below the recorded limit. At or above that limit, wait for a manager.

The **case** is one refund claim. An **event** is something that happens to it, such as a manager approving it. The **state** is where the case stands before that event. An approval means something different while a claim is waiting for review than after someone has already requested payment.

## Agree on the answers separately

An **expectation** says what you require. Write it before looking at what the current rule does. Otherwise it is easy to copy the same mistake into both.

| Situation | What must happen |
| --- | --- |
| The item passes inspection at exactly the limit. | Wait for a manager. Send no payment request yet. |
| The manager approves while the claim is waiting for review. | Request payment once for the saved amount. |
| The same approval arrives again. | Refuse it. Send no second request. |
| The item fails inspection, even one cent below the limit. | Decline the claim. |

The [sample rule](../examples/refunds.vow) has one explicit expectation, for the first row. The [sample history](../examples/refund-events.vow) also tries the two approvals in order. The failed inspection is a useful extra test to ask for. Writing a row in this table alone does not add a check.

## Hand a rule to your team

Copy these questions into a ticket or a message. Use invented names and amounts.

- What is one case, and how do we tell it apart from another?
- What has already happened? Which facts must we keep?
- What happens next, and who can report it?
- When must we act? When must we refuse?
- What should happen just below, exactly at and just above a limit?
- What counts as evidence that the work is done?
- Which questions still need a decision, and who can answer them?

Ask the person writing the rule to show you [a passing result and a deliberate failure](results.md). If both versions pass, check whether the disputed outcome was ever written down as an expectation.

For the person writing the file, see [how to express a decision and its expectations](language.md#choosing-an-outcome).
