# Read a check result

Start with the first line of the report. Then look for the case it describes and what the check covered.

| Result | What to do next |
| --- | --- |
| **PASS** | The checks passed. Confirm they covered the rule you care about. |
| **ERROR** | Start with the first problem. Compare the expected and actual decisions if the report shows both. |
| **REVIEW** | The versions differ. [Review the change](changes.md) with the policy owner. |
| **LIMITED** | Read what the check left out. It may have checked only that the file is readable. |
| **INCONCLUSIVE** | The question is still open. Ask the person running the check what stopped it. |

These are the labels in the current source build. The first release, v0.1, uses shorter reports.

## Why did the refund fail?

In the [refund example](../examples/refunds.vow), a claim that passes inspection at the limit must go to a manager. The compiler tries amounts below, at and above the limit. For each case, it compares the rule's decision with any expectation that applies.

Allow automatic payment at the limit and the check fails with `ERROR V204`. The report shows where the decision and the expectation disagree.

The item passed inspection. The refund and the limit are both one cent.

- **Expected** shows the shop's requirement to wait for a manager.
- **Actual** shows that the rule would request payment immediately.

**Why one cent if our limit is $50?** The example lets the desk set a different limit for each claim. The check looks for any allowed amount and limit that expose the mistake. One cent is enough. A $50 refund at a $50 limit would take the same wrong turn.

If the policy still requires review, fix the rule and keep the expectation. If the policy has changed, agree on the new outcome before updating either one.

## What does a pass cover?

Restore the original rule and the report says `PASS`. It checked one expectation across seven representative inputs. These are sample cases the compiler chose to cover the different decisions. [How the compiler chooses inputs](decision-checks.md#why-the-input-space-is-finite)

A pass can miss a requirement nobody wrote down. For instance, the refund example stops when it requests payment. If you also need evidence that the customer received the money, [track the work until a receipt arrives](handoffs.md#when-is-the-work-done).

When sharing a problem, include the rule version, the first message and the outcome you expected. Replace real customer details with sample values. Developers can [reproduce this failure](install.md#3-see-a-failing-case) or [check the scope of each command](verification.md).
