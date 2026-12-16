---
name: verify-business-rules
description: Check a business policy or workflow change with Vowfox. Use for .vow rules, approval thresholds, outstanding promises, late or repeated events, and changes affecting open cases. Skip unrelated code edits, copy changes and general policy questions.
---

# Verify business rules

Use a trusted `vow` executable from the project or a release. When reviewing an untrusted patch, use a compiler outside that patch. In an unpacked bundle use `./vow`. In a Vowfox source checkout use `./target/vow`. Check the installed version's commands with `--help`. If unavailable, distinguish manual findings from checks you actually ran.

## Keep the requirement independent

Find the approved process and its matching imports and locks. Keep them unchanged. If the only baseline comes from the proposed change itself, get the approved revision before claiming preservation. Use the same rule for external histories and expected answers.

Separate the owner's requirements, the current behavior and any assumptions. A branch in existing code tells you what happens today. A comment, ticket or AI suggestion alone cannot authorize changing an approved guarantee. Surface unresolved choices with a concrete case and continue the independent checks.

## Work through a change

- Read the current states, input types and outgoing requests. Use `vow inspect FILE` for names and `vow inspect FILE --requirements` for the application's responsibilities.
- For a new process, model one case at a time. Pin down the units, the exact boundary, a required success and a required refusal. Start from a project example or the edition 1 guide in `docs/language.md`. The compiler takes a structured `.vow` file. It cannot infer policy from prose.
- Keep existing expectations, named examples, commitments and flow properties intact unless the owner explicitly approves changing them. Add independent checks for the new requirement. Try just below, exactly at and just above a threshold. Consider a duplicate, a late reply and an already open case.
- If the change affects existing cases, ask which policy applies to work already open. Continue to compare both outcomes while that decision is pending.

Run these checks when their inputs exist. Substitute the actual file paths.

```sh
vow check candidate.vow
vow run candidate.vow history.vow --explain
vow diff approved.vow candidate.vow
```

A standalone history check only parses it. Replay it with the process. A history without expected answers only shows behavior. Check the original proposal before editing when possible, then repeat against the same approved baseline after the fix.

For changed record formats, compare with `vow diff OLD NEW --migration MAP`. For open flows use `vow diff OLD NEW --all-inputs` and check the declared scope. A bound on accepted events gives no real-time delivery guarantee.

## Start from a ticket

Suppose a librarian says "a ready hold can be collected once." Before writing the handler, agree on the second attempt. If the owner wants it refused, save these answers in `history.vow`.

```text
in Ready
Desk.Collect -> Collected
Desk.Collect -> reject AlreadyCollected
```

Use the project's names if there is an existing model. For a new process this complete `candidate.vow` records the decision for one hold.

```text
edition 1
module Library.Desk version 1
key Hold
source Desk = Prepare | Collect

process Pickup by Hold {
  state Ready | Collected
  start Desk.Prepare -> Ready
  in Ready {
    on Desk.Collect -> Collected
    expect Desk.Collect -> Collected
  }
  in Collected {
    on Desk.Collect -> reject AlreadyCollected
    expect Desk.Collect -> reject AlreadyCollected
  }
  otherwise reject OutOfOrder
}
```

Check the process and replay the history. This example assumes the application serializes events per hold. It leaves concurrent writes and physical handover to the application.

## Interpret the evidence

Read the report as well as the exit status. A candidate can pass after losing a requirement. A comparison can return zero with `REVIEW` or a partial check with `LIMITED`.

- `PASS` covers the stated checks. Look for an important condition missing from both the rules and expectations.
- `REVIEW` needs a decision. Identify changed behavior and added, removed or altered requirements separately. A deliberate policy change can legitimately remain in review.
- `ERROR` needs investigation. Preserve the failing example. Fix the rule when it violates the requirement. Never edit the expected answer just to get a pass.
- `LIMITED`, `INCONCLUSIVE`, missing evidence or a failed command leave the corresponding question open.

When asked to generate code, use `vow build FILE -o DIR` after verification. Choose a fresh directory. An unsuccessful build can leave old files behind. Keep experimental output out of an approval decision. A payment request does not establish that the bank paid.

Report what changed, one concrete case with the before and after decisions, the checks and their scope, and any choice left to the owner. Never describe a generated rule, passing check or exit code as business approval.
