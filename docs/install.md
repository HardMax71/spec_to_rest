# Install and run the compiler

Use the compiler on your computer to check private rules or examples with several files. This walkthrough runs the [refund example](../examples/refunds.vow) and shows what happens when you change the approval rule.

## Install the compiler

These instructions and reports follow the current source build. [Release v0.1](https://github.com/HardMax71/vowfox/blob/v0.1/README.md#install-the-compiler) has a standalone executable, an earlier set of examples and shorter reports. Use the guide included with your download if it differs.

Download the archive and matching `.sha256` file from [Releases](https://github.com/HardMax71/vowfox/releases). For the current source build, the package includes Z3 and a private Java runtime shared by the compiler and TLC. You can check files and generate Scala without installing any of these tools separately.

| Machine | Archive |
| --- | --- |
| Linux x86-64 | `vow-linux-x86_64.tar.gz` |
| Linux ARM64 | `vow-linux-arm64.tar.gz` |
| macOS, Apple Silicon only | `vow-darwin-arm64.tar.gz` |

In the download directory, set `archive` to your filename. On macOS use `shasum -a 256 -c` in place of `sha256sum -c`.

```sh
archive=vow-linux-x86_64.tar.gz
sha256sum -c "$archive.sha256" &&
  mkdir vow-bundle &&
  tar -xzf "$archive" -C vow-bundle &&
  cd vow-bundle &&
  ./vow --help
```

Run the examples from the unpacked directory. Keep `vow` and `runtime/` together. To put the command on your path, leave the directory in place and link the launcher.

```sh
mkdir -p "$HOME/.local/bin"
ln -s "$PWD/vow" "$HOME/.local/bin/vow"
```

From a [source checkout](CONTRIBUTING.md), use `./target/vow` wherever you see `./vow`. The [verification tools](CONTRIBUTING.md#verification-tools) run locally. Your generated application needs neither solver.

## Does a refund at the limit need approval?

A shop pays refunds below the limit automatically after inspection. At or above the limit, a manager must approve before the shop requests payment. In [refunds.vow](../examples/refunds.vow), `on` implements the rule. The separate `expect` checks the boundary.

```text
on Inspector.Passed when amount < limit -> Requested emit Refunds.Pay(amount)
  else -> Review(amount)

expect Inspector.Passed when amount == limit -> Review(amount)
```

### 1. Check the rule

```sh
./vow check examples/refunds.vow
```

```text
PASS  Shop.Returns v1

All declared rules hold.
Checked 1 expectation across 7 representative inputs.
Z3 checked the typed inputs.
```

A passing check covers the stated expectation. The checker groups amounts by the comparisons the rules make. Here, any two equal amounts take the same branch. [How representative inputs work](decision-checks.md#why-the-input-space-is-finite)

### 2. Replay one refund

```sh
./vow run examples/refunds.vow examples/refund-events.vow
```

The [history](../examples/refund-events.vow) starts with a refund of 5,000 cents and a limit of 5,000. Inspection sends it to review. The manager approves twice. The first approval requests payment, the second is rejected as `OutOfOrder`. Simulation sends no money.

### 3. See a failing case

Run `cp examples/refunds.vow mistake.vow`. In `mistake.vow`, change `amount < limit` to `amount <= limit` in the handler. Keep the expectation as written.

```sh
./vow check mistake.vow
```

```text
ERROR V204  Refund did not meet this expectation.
  --> mistake.vow:18:12

  18 |     expect Inspector.Passed when amount == limit -> Review(amount)
     |            ^^^^^^^^^^^^^^^^

  State     Pending(amount=1, limit=1)
  Event     Inspector.Passed

  Expected  Move to Review(amount=1)
  Actual    Move to Requested and request Refunds.Pay(amount=1)

Check the rule on line 15.
```

One cent is enough to expose the bug. Line 18 states the expectation. On line 15, restore `<` so equality goes to review. [How to read a result](results.md#why-did-the-refund-fail)

### 4. Generate the decision

```sh
./vow build examples/refunds.vow -o out
```

Use `out/RefundDecision.scala` in your application. Compile `out/RefundDecisionChecks.scala` alongside it to test the generated behavior. [Run both with Scala Native](scala.md).

## Use a coding agent

A coding agent with terminal access can run the compiler directly. The optional [verify-business-rules skill](../skills/verify-business-rules/SKILL.md) gives it a short review procedure. It includes a complete example that starts with a library pickup request and checks what happens when someone tries to collect the same item twice. Read the instructions before enabling them.

The source checkout already links the skill into both project directories below. For another project, save the original `SKILL.md`, including the [name and description](https://agentskills.io/specification), in the directory for your client.

| Client | Project directory |
| --- | --- |
| [Codex](https://developers.openai.com/codex/skills/) or [GitHub Copilot](https://docs.github.com/en/copilot/concepts/agents/about-agent-skills) | `.agents/skills/verify-business-rules/` |
| [Claude Code](https://code.claude.com/docs/en/skills) | `.claude/skills/verify-business-rules/` |

Start a fresh session. If the agent doesn't select the skill, ask it to use `verify-business-rules` or give it the file directly. If it cannot run commands, ask for a draft and have someone run the checks locally.

### Reproduce a review

The [refund policy review](agents.md) adds a $200 cap. Use the current source build to reproduce the two mistakes in the draft. Run these commands from the repository root or use `./vow` in a bundle that includes `benchmarks/agents/`.

```sh
./target/vow check benchmarks/agents/proposal.vow
./target/vow diff examples/refunds.vow benchmarks/agents/proposal.vow
./target/vow run benchmarks/agents/proposal.vow benchmarks/agents/cap.vow --explain
```

The first command passes. The second catches the broken desk limit. The third catches the $200 mistake. Repeat all three with the corrected draft. Expect `PASS`, `REVIEW` and a successful replay. The comparison still needs review because the policy changed.

[Test the agent separately](agent-evaluation.md) if you want to measure whether it uses the compiler and improves the result.
