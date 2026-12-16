# Vowfox

Vowfox checks business rules against the outcomes you expect. If the two disagree, it can show you a case where someone would get the wrong answer.

## Does a refund at the limit need approval?

A shop tells staff, "You can refund up to $50 after inspection." One person reads that as including $50. Another sends every refund of $50 or more to a manager. Both agree on almost every sale.

Here is the policy the shop owner wants. Assume the item passed inspection.

| Refund | What should happen |
| --- | --- |
| $49.99 | Request payment automatically. |
| $50.00 | Ask a manager to review it. |
| $50.01 | Ask a manager to review it. |

The middle row settles the disagreement. If the rule allows automatic payment at $50, the check fails. The report shows the refund amount, the expected review and the payment request the rule would make instead. **Checking a rule sends no money.**

[Try changing the refund rule](https://hardmax71.github.io/vowfox/#does-a-refund-at-the-limit-need-approval) or [read the result step by step](docs/results.md). You can do both without installing anything.

## Where to go next

Pick a case two people might handle differently. [Describe the rule](docs/review.md) in your own words and agree on a few outcomes. Someone on your team then writes the rules and expectations in a `.vow` file. The compiler is the tool that checks that file.

- If a coding agent helps with a change, [ask it to check the draft](docs/agents.md) against cases you trust.
- If several teams share the work, [follow an order from payment to dispatch](docs/handoffs.md).
- If a policy is changing, [decide what happens to open cases](docs/changes.md).
- To find a situation like yours, [browse examples from other teams](docs/examples.md).

## Install the compiler

Edition 1 is a preview. [Install and run the compiler](docs/install.md) to check files on your computer. Developers can [write a process](docs/language.md) and [generate Scala code and tests](docs/scala.md). Your application saves the decision and carries out the work.
