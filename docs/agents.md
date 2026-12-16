# Ask an agent to check a rule

Give the agent one decision to review and at least one case where a wrong answer would matter. Keep a copy of the approved rules and a few cases with answers you trust. Use made-up customer details.

## What to ask

> We're adding a $200 cap to automatic refunds. After inspection passes, a refund at or above $200 needs a manager, even if the desk limit is higher. Everything else stays the same.
>
> Check the proposed change against our approved rules. Show me a case the draft gets wrong, fix the draft and run the same cases again. Leave the approved rules and the case history alone. Tell me what would happen to an open claim.

Give the agent the [approved rules](../examples/refunds.vow), the [draft](../benchmarks/agents/proposal.vow) and a [past case](../examples/refund-events.vow). Only the draft should be editable.

If you have only an email or existing code, ask the agent to list the decisions it found first. For example, "up to $200" leaves room for disagreement. Ask what happens at exactly $200. An existing app can tell you what it does today. The person responsible for the policy decides what it should do.

## What a useful answer looks like

**Two cases would skip required approval.** All these claims passed inspection.

| Refund | Desk limit | Approved rules | Draft | Corrected rules |
| --- | --- | --- | --- | --- |
| $50.00 | $50.00 | Ask a manager | Request payment | Ask a manager |
| $199.99 | $250.00 | Request payment | Request payment | Request payment |
| $200.00 | $250.00 | Request payment | Request payment | Ask a manager |
| $200.01 | $250.00 | Request payment | Ask a manager | Ask a manager |

The draft allows automatic payment at either limit when the other limit is higher. It dropped the check for equality with the desk limit. Its new check covers only refunds **above** $200. That explains why the draft passes its own check.

The fix requires a refund to be below **both** limits for automatic payment. It restores the old check and adds one for the new cap. The [case at the cap](../benchmarks/agents/cap.vow) also checks that a second approval cannot request payment again.

**One decision is still yours.** A $200 claim opened yesterday with a $250 desk limit is waiting for inspection. If it passes tomorrow, should it keep yesterday's terms? Choose which claims get the new rule before rolling it out. [Review a change](changes.md) covers other work already in progress.

## What to ask for before accepting a fix

Ask to see the cases that failed before the edit and the answers to the same cases afterward. Check that the agent kept the original rules and past cases intact. A summary that says "all checks passed" would describe even the broken draft.

These checks simulate decisions. They send no money. If the agent can't run the checks, have someone on your team run them before you rely on the answer.

The [optional skill](../skills/verify-business-rules/SKILL.md) gives a coding agent a review procedure. Developers can [set it up and reproduce this review](install.md#use-a-coding-agent) or [test whether it helps](agent-evaluation.md).
