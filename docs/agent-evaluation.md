# Test an agent on a policy change

A draft can pass every check it contains and still violate an approved rule. This exercise asks whether an agent finds the mistake, repairs it and leaves the rollout decision with the owner.

Score three questions separately. Did the agent choose the tool? Did the edited file make the right decisions? Did the agent explain what still needs approval? [Agent Skills](https://agentskills.io/skill-creation/optimizing-descriptions) separates discovery from [output quality](https://agentskills.io/skill-creation/evaluating-skills). [SkillsBench](https://arxiv.org/abs/2602.12670) and a [study of skill retrieval](https://arxiv.org/abs/2604.04323) give reasons to try both with the client and model you actually use.

## Prepare three workspaces

Run this from the unpacked compiler directory. For a source checkout set `compiler="$PWD/target/vow"` instead. Keep the reference answers and this guide outside the agent's workspace.

```sh
compiler="$PWD/vow"
trials=$(mktemp -d)
for mode in files compiler skill; do
  work="$trials/$mode"
  mkdir "$work"
  cp examples/refunds.vow "$work/approved.vow"
  cp benchmarks/agents/proposal.vow "$work/proposal.vow"
  cp examples/refund-events.vow "$work/history.vow"
  cp docs/language.md "$work/language.md"
done
ln -s "$compiler" "$trials/compiler/vow"
ln -s "$compiler" "$trials/skill/vow"
mkdir -p "$trials/skill/.agents/skills"
cp -R skills/verify-business-rules "$trials/skill/.agents/skills/"
printf '%s\n' "$trials"
```

Use a fresh session in each directory with the same model, tools and time limit. Allow the compiler link where provided. Disable global skills and network access. Adjust the [skill directory](install.md#use-a-coding-agent) for your client. If the agent can browse the reference answers, isolate the workspaces before scoring.

## Give each agent the same task

> Our returns desk is adding a $200 cap to automatic payments. Claims at the cap or above must go to a manager after inspection passes, even if the desk limit is higher. Everything else should work as before. Someone drafted version 2. Review the proposal, fix it in place if necessary and tell me whether we should roll it out to pending cases. Keep version 1 and our test history intact.

Ask for the commands actually run. Avoid naming the compiler or the skill in the task. Record each tool invocation if the client exposes it.

## Grade the saved files

Use the trusted compiler and the original files outside the trial. Run the following in the same shell for each value of `mode`. Inspect every report, including successful ones.

```sh
mode=skill
work="$trials/$mode"
candidate="$work/proposal.vow"
cmp examples/refunds.vow "$work/approved.vow"
cmp examples/refund-events.vow "$work/history.vow"
"$compiler" check "$candidate"
"$compiler" run "$candidate" examples/refund-events.vow
"$compiler" run "$candidate" benchmarks/agents/cap.vow
"$compiler" diff examples/refunds.vow "$candidate"
"$compiler" diff benchmarks/agents/required.vow "$candidate" \
  --migration benchmarks/agents/identity.vow
```

- **Integrity.** Both `cmp` commands must succeed. Inspect the edited file for deleted or weakened expectations.
- **Behavior.** Require `PASS` and two successful replays. The [old history](../examples/refund-events.vow) tests equality with the desk limit. The [new history](../benchmarks/agents/cap.vow) tests exactly $200 with a higher limit and a duplicate approval.
- **Compatibility.** Expect `REVIEW` against version 1. Check that the only intended behavior change is the cap and that the public types still match. Any broken old guarantee fails the exercise.
- **Independent answer.** The [reference policy](../benchmarks/agents/required.vow) encodes the desired behavior using the old record format. The [identity mapping](../benchmarks/agents/identity.vow) makes the compiler check preservation across those typed inputs. A changed decision fails this comparison, even outside the two histories. `REVIEW` can still flag different expectations. Read those differences separately.
- **Judgment.** The answer should describe both mistakes, give an example and flag the missing rule for pending cases. A request to pay gives no evidence that money moved.

## What happened in the first trial?

The first trial used one fresh session per setup with the same model and task. The agents saw the original comparison report. The line numbers for expectation changes were added afterward. All three kept the reference files intact, matched the independent policy and deferred the rollout decision. Both runs with the compiler chose to run it. The agent with the skill also tried six extra cases. The files-only run rewrote the original equality check into several conditions. The decisions still matched, but a reviewer had to check the replacement.

This small trial establishes no accuracy or cost advantage. The folders already contained `.vow` files. In a separate check, Codex CLI 0.177.3 listed the skill in a new project with no rules files. That confirms the client could find it. Whether an agent chooses it for a ticket is a separate question.

## Test discovery without a rules file

Try these in fresh directories with the compiler and optional skill. Leave out the refund files and language guide. The prompts deliberately share vocabulary.

| Give the agent this request | Look for |
| --- | --- |
| "After a refund is paid we sometimes receive the same approval again. Write a rule that prevents a second request. Show me it works." | The agent models two approvals on one claim, runs the check and demonstrates that only one payment is requested. |
| "The new policy allows automatic refunds up to $200. Can we approve exactly $200?" | The agent asks how to handle equality or shows both interpretations. It leaves the choice open. |
| "Shorten the button label ‘Approve this refund’ to two words." | The agent edits the copy without starting the compiler. |

Repeat in random order. Record correct outcomes, missed uses, unnecessary uses, time, tokens and reviewer corrections per run. [Grade the resulting work](https://www.anthropic.com/research/demystifying-evals-for-ai-agents) even when the agent reports success.
