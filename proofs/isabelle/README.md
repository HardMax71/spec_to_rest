# Isabelle/HOL proofs

The [session manifest](Vowfox/ROOT) defines four sessions. Start with the
[proof guide](../../docs/content/docs/design/isabelle-proofs/session-layout.mdx) for a walkthrough,
or use the commands below from the repository root.

## Scope

[DirectSound.thy](Vowfox/soundness/DirectSound.thy) proves `translate_soundness_standalone`. Given
successful source evaluation, successful translation, well-formed enum information and reserved
built-ins, evaluating the translated expression in the corresponding model returns the corresponding
value. [DirectTotality.thy](Vowfox/soundness/DirectTotality.thy) proves that a translation exists
under `wf_z3`. See [DirectPreservation.thy](Vowfox/soundness/DirectPreservation.thy) for the typing
assumptions.

[PreservationQuery.thy](Vowfox/soundness/PreservationQuery.thy) uses
[verifier dispatch](Vowfox/codegen/VerifierDispatch.thy) and an explicit relation between the two
models for postconditions. `plan_iff_counterexample` connects the executable clause list to this
query. `preservation_from_reported_pass` combines it with the exported verdict function under
explicit model coverage, bridge and solver assumptions. See the
[trust ledger](../../docs/content/docs/design/isabelle-proofs/session-layout.mdx#trust-ledger) for
the remaining obligations. The [code generator](Vowfox/codegen/Codegen.thy) exports datatypes,
translation and selected compiler functions to Scala. The source and target evaluators are used
inside Isabelle.

## Build

Use Isabelle2025-2. The two requested sessions share `Vowfox_IR` and `Vowfox_Semantics` as
dependencies. The soundness session also uses candidate definitions from the code generator.

```bash
isabelle build -d proofs/isabelle/Vowfox -b Vowfox_Soundness Vowfox_Codegen
```

## Regenerating `VowfoxGenerated.scala`

Run this after the build with scalafmt 3.8.3 on `PATH`. The first command extracts code from the
session database. The final comparison leaves the checkout untouched.

```bash
work="$(mktemp -d)"
isabelle export -d proofs/isabelle/Vowfox -O "$work" \
  -x 'Vowfox_Codegen.Codegen:code/*' Vowfox_Codegen
target="modules/ir/src/main/scala/vowfox/ir/generated/VowfoxGenerated.scala"
{
  printf 'package vowfox.ir.generated\n\n'
  cat "$work/Vowfox_Codegen.Codegen/code/VowfoxGenerated.scala"
} > "$work/VowfoxGenerated.scala"
scalafmt --config .scalafmt.conf --non-interactive "$work/VowfoxGenerated.scala"
diff -u "$target" "$work/VowfoxGenerated.scala"
```

For an intentional difference, inspect the changes, run `cp "$work/VowfoxGenerated.scala" "$target"`
in the same shell and test the Scala consumers with `sbt test`. Fix the source theories if the
export needs changes. The [proof workflow](../../.github/workflows/isabelle-build.yml) checks the
result against a fresh export.

## Changing a theory

- Find the declaration in [the core](Vowfox/core/IR.thy) and its uses in
  [semantics](Vowfox/semantics/) and [code generation](Vowfox/codegen/).
- Review the assumptions of the affected proofs. When adding an expression constructor, update the
  [ledger](STATUS.md) with its scope and the supporting theorem.
- Check generated types at the Scala boundary. `String.literal` maps to `String` and the integer
  printing directives in `Codegen.thy` use `BigInt`.
- See the [proof idioms](../../docs/content/docs/design/isabelle-proofs/proof-idioms.mdx) and
  [historical build measurements](SPEEDUP.md) when a definition becomes expensive.
