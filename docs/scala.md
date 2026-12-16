# Use a decision in Scala

Build a small program that answers one question. When a $50 refund passes inspection and the limit is $50, does the shop need a manager?

`vow build` generates the decision and its tests. The [refund demo](../examples/RefundDemo.scala) calls that decision and prints the answer. In a real application you also save the result and deliver any requests. To combine several processes, [embed a flow](host.md).

## Run a test application

To compile the demo, install Scala CLI, a JDK and [Clang for Scala Native](https://scala-native.org/en/stable/user/setup.html) on the build machine. Generating the source alone needs only the [compiler bundle](install.md). Run the commands from the unpacked bundle. The resulting program needs no JVM.

```sh
./vow build examples/refunds.vow -o out
scala-cli --power package --native --native-version 0.5.10 \
  --scala 3.6.3 -deprecation -feature -Wunused:all -Werror --server=false --jvm system \
  out/RefundDecision.scala examples/RefundDemo.scala -o out/refund-demo
./out/refund-demo
```

```text
Commit(Review(5000),List())
```

`Review(5000)` means a manager must review the refund of 5,000 cents. The empty list means there is no payment request to deliver.

## Calling a decision from Scala

```scala
import vow.generated.Shop.Returns.RefundDecision as Refund

val decision =
  for
    amount <- Refund.Cents(5000)
    limit  <- Refund.Cents(5000)
  yield Refund.decide(
    Some(Refund.State.Pending(amount, limit)),
    Refund.Event.Inspector_Passed
  )
```

There are three different outcomes to handle.

| Result of this example's `for` expression | Application action |
| --- | --- |
| `None` | A constructor rejected a value. Report the invalid input. The decision never ran. |
| `Some(Reject(reason))` | Keep the prior state. There is no work to send. |
| `Some(Commit(next, requests))` | Save the next state and queue the requests in order, together. |

Pass `None` **as the first argument of `decide`** only when opening a fresh case. If decoding a saved state fails, stop and investigate. Starting over could authorize the same work twice.

Run `./vow inspect examples/refunds.vow --requirements` to list external requests and commit assumptions. Deduplicate inputs, keep the issuing policy version and retry delivery with stable IDs. A trusted receipt establishes whether the recipient actually performed the work.

## Decode fields at the boundary

The generated [opaque types](https://docs.scala-lang.org/scala3/reference/other-new-features/opaques-details.html) let you pass checked cents to a function taking `Int`. A raw `Int` cannot stand in for `Cents`. Check calculated amounts again before using them.

| Source value | Scala representation |
| --- | --- |
| Key | Nonempty `String`. The constructor returns `None` for an empty key. |
| Integer or decimal | `Int` within the declared range. Pass decimals as minor units. |
| Instant | Nonnegative `Long` in Unix milliseconds. |
| Named choice | Generated enum, such as `NoticeDecision.Channel.Letter`. Store its name because positions may change. |
| Optional or bounded sequence | `Option` or `List` of the generated item enum. The outer constructor checks validity. |

The generated decision contains every type it uses. You can compile it without the library files. A selected type uses its local name, subject to the usual Scala name escapes. A type available only through a port gets a qualified name such as `Imported_Store_Types_Cents`. Each standalone decision owns its opaque types. When passing data between separately generated decisions, construct values for the receiving decision.

Fields keep their source names. The generator prefixes conflicting field names with `f_` and conflicting type names with `T_`. Standalone decisions join the port and alternative with an underscore, as in `Event.Inspector_Passed`.

Inside a [generated flow](host.md#read-the-generated-api), participants that import the same type from the same pinned library share one Scala type. The flow exposes public ports as cases such as `Event.DeskSubmit`. It routes internal messages itself.

To reschedule a deadline, read the saved due time. To list open obligations, call `pending` on the committed state. For a journaled case, [append through the journal](journal.md#use-the-generated-code) to retain receipt identities.

```scala
import vow.generated.Billing.Credits.CreditDecision as Credit

def outstanding(saved: Credit.State): List[Credit.Commitment] =
  Credit.pending(saved)
```

## Check the compiled decision

Compile the generated checks with the decision. Keep the checks out of the production program. You can also call `verify()` from your own test runner.

```sh
./vow build examples/refunds.vow
scala-cli --power package --native --native-version 0.5.10 \
  --scala 3.6.3 -deprecation -feature -Wunused:all -Werror --server=false --jvm system \
  out/RefundDecision.scala out/RefundDecisionChecks.scala -o out/check-refunds
./out/check-refunds
```

```text
OK Shop.Returns.Refund v1 | 34 decision tests passed
```

The test executable stops at the first discrepancy and shows the previous state, incoming event, expected decision and actual decision. Keep the tests separate from the production application. [What these tests cover](code-checks.md#checking-generated-code)

To check that the generated Scala decision matches the process handlers, add [`--proof`](code-checks.md#check-the-emitted-decision) to `build` and run the resulting theory with Isabelle on the build machine.

## Keep generated files together

Use a separate output directory per version. A successful build replaces the decision and checks. A failed analysis leaves earlier files in place. If a write is interrupted, rerun it before using the pair. Each file is replaced atomically, but the two replacements are separate operations.

`sourceHash` identifies the exact UTF-8 source, including whitespace and [resolved dependencies](decision-checks.md#static-checks). Compare it with `inspect`. A process converter also records `fromHash`, `toHash` and `mappingHash`. The checks reject a stale combination, even if the version number stayed the same. A digest alone cannot authenticate a compiler or executable.

`V206` with status 3 means the generated suite exceeds `--budget`. Count the named steps, representative inputs and one input per state and event pair handled solely by the default. Migration suites also check two case keys and each distinct record tested directly. [How the tests choose inputs](code-checks.md#checking-generated-code)

## More complete applications

| Process | Test application | What it checks |
| --- | --- | --- |
| [Library](../examples/loans/v2.vow) | [LoanDemo](../examples/loans/LoanDemo.scala) | A return in the old format still restocks the right copy. |
| [Manufacturing](../examples/manufacturing.vow) | [OrderDemo](../examples/OrderDemo.scala) | A release must identify the approved drawing. |
| [Printing](../examples/printing/v2.vow) | [PrintDemo](../examples/printing/PrintDemo.scala) | A recount after an upgrade still identifies the original receipt. |
| [Freight](../examples/freight/v2.vow) | [QuoteDemo](../examples/freight/QuoteDemo.scala) | A late reply must match the pending revision. |
| [Returns](../examples/refunds.vow) | [RefundDemo](../examples/RefundDemo.scala) | A refund exactly at the limit goes to review. |
