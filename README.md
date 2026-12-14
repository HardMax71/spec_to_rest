# Vowfox

A carrier confirms a two-place reservation a day late. This morning the desk began approving only one place at a time. Does yesterday's customer still get the agreed price?

Write the decision in a `.vow` file. Use `vow check` to test its rules, `vow diff` to see how a change affects existing cases, and `vow build` to generate a Scala 3 module for your application.

**Edition 1 is a working preview.** The compiler runs locally. It checks one decision at a time, including decisions for cases already in progress. Your application stores each case, accepts events and delivers the requests a decision returns. [What the checks cover](VERIFICATION.md)

## Try a policy change

From the Linux x86-64 bundle, run the following in the extracted directory. From a source checkout, [build the compiler](CONTRIBUTING.md) and substitute `./target/vow` for `./vow`.

```sh
./vow check examples/freight/v2.vow
./vow diff examples/freight/v1.vow examples/freight/v2.vow
./vow build examples/freight/v2.vow --out out
```

[Version 1](examples/freight/v1.vow) lets a clerk approve two places. [Version 2](examples/freight/v2.vow) changes one guard. The comparison supplies an example a developer can replay.

```text
CHANGE | Review(places=2, cents=1, revision=1) / Desk.Approve(revision=1)
  Prior history: Desk.Open(places=2, cents=1)
  Before: Waiting(places=2, cents=1, revision=1) emit Booking.Reserve(places=2, revision=1)
  After:  reject NotApplicable
```

The old reservation still needs an answer. In the `Checking` state, an expectation fixes what happens after a timeout.

```text
expect Carrier.Accepted(revision as reply) when reply == revision
  -> Sent(cents) emit Customer.Quote(cents, revision)
```

Try adding `and places == 1` to the matching `on Carrier.Accepted` guard in that state. Leave `expect` unchanged. Checking now fails with `V204` and a two-place counterexample. An expectation checks the decision independently. It never handles a message itself.

## Call the result

The build writes `out/QuoteDecision.scala`. The [example caller](examples/freight/QuoteDemo.scala) runs on an ordinary JVM. With Scala CLI and a JDK installed, run it alongside the generated source.

```sh
scala-cli run out/QuoteDecision.scala examples/freight/QuoteDemo.scala --scala 3.6.3 --server=false
```

```text
Commit(Sent(12500),List(Customer_Quote(12500,1)))
```

The caller supplies yesterday's pending reservation, observes a timeout, rejects a stale reply and handles the matching confirmation. The result asks the host to send the original 12,500-cent quote. No customer has been contacted.

The compiler executable requires no installed Scala toolchain or external solver. Compile the generated source as part of your Scala application. It needs only the Scala standard libraries. Keep generated files in a dedicated output directory. Successful builds replace the module of the same name. Failed checks leave earlier files in place.

## Next steps

- [Read the language and command reference](LANGUAGE.md).
- [Review a refund at the approval threshold](examples/refunds.vow) or [a revised manufacturing drawing](examples/manufacturing.vow).
- [Inspect the verification method and its limits](VERIFICATION.md).
- [Build from source and run the test suite](CONTRIBUTING.md).

This edition retires the former `.spec` frontend and its REST generators. Prior releases remain in Git history. There is no automatic conversion from a partial service contract to a complete decision.
