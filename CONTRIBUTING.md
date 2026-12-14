# Building the compiler

Use JDK 21 and sbt. The project pins Scala 3.6.3 and sbt 1.10.7. Install a GraalVM 21 JDK with `native-image` on the path for the standalone Linux executable. Set `JAVA_HOME` to that JDK. A JVM-only development run needs no native toolchain.

```sh
sbt "driver/run check examples/freight/v2.vow"
sbt validate
sbt driver/nativeImage
./target/vow diff examples/freight/v1.vow examples/freight/v2.vow
```

Run from the repository root. `validate` checks Scalafmt, Scalafix, source quality, architecture and tests. The generated-code test invokes the Scala compiler with only the standard Scala libraries on the target classpath. A separate JVM runs the resulting example.

For coverage, run `sbt coverage test coverageAggregate` in a fresh checkout. CI requires at least 85% statement and 75% branch coverage. Build a release binary separately without instrumentation. For the proofs, use Isabelle2025-2.

```sh
isabelle build -j 1 -o threads=2 -D proofs
```

The [Isabelle distribution](https://isabelle.in.tum.de/website-Isabelle2025-2/installation.html) also provides the Docker image used by CI. The installed compiler does not need Isabelle.

## Where a change belongs

| Module | Responsibility |
| --- | --- |
| [syntax](modules/syntax/src/main) | ANTLR grammar and source locations. No business interpretation. |
| [kernel](modules/kernel/src/main/scala/vow) | Name resolution, typed plans, verification, release comparison and Scala generation. Keep the kernel deterministic. |
| [driver](modules/driver/src/main/scala/vow/driver) | Command line, ASCII diagnostics, file ownership and publication. Use Cats Effect here for effects. |
| [arch](modules/arch/src/test/scala/vowfox/arch) | Dependency and source checks. Keep configuration out of the generated application. |

Run `sbt scalafixAll scalafmtAll scalafmtSbt` after editing Scala code. Concrete definitions must span multiple lines. The duplicate gate compares disjoint method bodies and blocks of at least five lines and 75 significant tokens. It rejects normalized edit similarity strictly above 0.8. No grandfathered pairs are allowed.

A change to the grammar needs a positive example and a failing one with a useful location. When changing a decision rule, test an existing case, the same event on a fresh case and a counterexample to the intended outcome. If a change can distinguish values that the verifier currently groups together, update the verifier and the [proof assumptions](VERIFICATION.md) before allowing the new syntax.

The earlier REST generator is available in Git history at `ee3dfcf8`. Its proofs, fixtures and deployment contracts apply to the previous language. Keep its assumptions out of the edition 1 kernel.
