# Vowfox

Write a business rule in `.vow`, check it against the outcomes you expect, then generate a Scala 3 decision and its tests. When the rule changes, compare both versions to see which cases get a different answer.

**Edition 1 is a preview.** The compiler decides what should happen next. Your application saves the decision and carries out any work it requests.

## Install the compiler

Download the archive and matching `.sha256` file from [Releases](https://github.com/HardMax71/vowfox/releases). The compiler package includes Z3 and one private Java runtime shared by the compiler and TLC. No separate installation of Java, Scala, Node.js or solvers is needed.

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

From a [source checkout](docs/CONTRIBUTING.md), use `./target/vow` wherever you see `./vow`. The [verification tools](docs/CONTRIBUTING.md#verification-tools) run locally. Your generated application needs neither solver.

The package layout and output below describe the current source build. The v0.1 release prints shorter reports with the same diagnostic codes.

## Does a refund at the limit need approval?

A shop pays refunds below the limit automatically after inspection. At the limit, a manager must approve. In [refunds.vow](examples/refunds.vow), `on` implements the rule. The separate `expect` checks the boundary.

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

The checker groups amounts by the comparisons the rules make. Here, any two equal amounts take the same branch. [How representative inputs work](docs/decision-checks.md#why-the-input-space-is-finite)

### 2. Replay one refund

```sh
./vow run examples/refunds.vow examples/refund-events.vow
```

The [history](examples/refund-events.vow) starts with a refund of 5,000 cents and a limit of 5,000. Inspection sends it to review. The manager approves twice. The first approval requests payment, the second is rejected as `OutOfOrder`. Simulation sends no money.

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

One cent is enough to expose the bug. Line 18 states the rule. On line 15, restore `<` so equality goes to review. [How to read a result](docs/commands.md#read-a-result)

### 4. Generate the decision

```sh
./vow build examples/refunds.vow -o out
```

Use `out/RefundDecision.scala` in your application. Compile `out/RefundDecisionChecks.scala` alongside it to test the generated behavior. [Run both with Scala Native](docs/scala.md).

## Where to go next

| Task | Start here |
| --- | --- |
| Write my own process | [States, events and types](docs/language.md) or [editor setup](editor/README.md) |
| Track what a customer is owed | [Commitments and deadlines](docs/commitments.md) or [receipt corrections](docs/journal.md) |
| Coordinate payment and stock | [Connect processes](docs/flows.md) or [replay a case locally](docs/workers.md) |
| Try difficult cases across industries | [Five startup workflows](docs/startups.md) |
| Change a policy or upgrade existing cases | [Compare two versions](docs/migrations.md) |
| Check a result or look up a flag | [Verification limits](docs/verification.md) or [command reference](docs/commands.md) |

Coming from the earlier REST generator? Its `.spec` files describe a different language. Rewrite each decision in `.vow`. The [previous source](https://github.com/HardMax71/vowfox/tree/ee3dfcf8) remains available.
