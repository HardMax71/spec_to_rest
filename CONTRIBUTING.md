# Building the compiler

Use a branch such as `fix/timeout-diagnostic` and a Conventional Commits title such as `fix: show the failing deadline`. The pull request check validates both. Use a short description of the behavior change and link the relevant issue.

Use JDK 21 and sbt. The project pins Scala 3.6.3 and sbt 1.10.7. Install a GraalVM 21 JDK with `native-image` on the path for the standalone native executable. Set `JAVA_HOME` to that JDK. A JVM-only development run needs no native toolchain.

Use the JVM only for development, compilation and verification. Distributed executables and production deployments must run without a JVM. Keep generated Scala portable and free of Java-specific APIs.

```sh
sbt validate
sbt driver/nativeImage
```

Run from the repository root. Scala warnings fail the build locally and in CI. The same `-Werror` rule applies to tests, generated code and the Scala Native test applications. `validate` checks Scalafmt, Scalafix, source quality, architecture and tests. The generated-code test compiles against the Scala standard libraries and runs the test applications on a separate JVM.

After changing code generation, run the same native checks as CI. This requires Scala CLI and [Clang](https://scala-native.org/en/stable/user/setup.html).

```sh
sbt -Dvow.native=target/vow driver/nativeImage validate
```

The test discovers `.vow` files under `examples/` and in the driver's test resources, checks the research corpus and compares consecutive versions. For a schema change, add a `.vow` file next to the example versions. The test matches its header to a pair of consecutive fixtures, verifies the mapping and rejects duplicate or unmatched files. It compiles the newest version of each module and process with any converter for that version. Both generation commands produce their test suites in the same invocation. The test runner calls each suite's `verify()` before running the examples. Each module gets its own output directory. The native compiler and test executable run without Java on `PATH`.

For a process with imports, keep its versioned `.vow` files under the process directory. Inspect each affected process and commit its `.vow.lock` after reviewing the dependency changes. Tests resolve fixtures in place and generate code in a temporary directory. They never refresh the locks. Keep the sources and locks in LF format because line endings contribute to their hashes.

To add a test application, put a file named `NameDemo.scala` under `examples/` with a matching `object NameDemo` and a `main` method. Keep assertions in the application. Add its output to [TestApps.expected](modules/driver/src/test/resources/TestApps.expected) in filename order. Both backends must produce the same output.

For coverage, run `sbt coverage test coverageAggregate` in a fresh checkout. CI requires at least 85% statement and 75% branch coverage. Build a release binary separately without instrumentation. For the proofs, use Isabelle2025-2.

```sh
isabelle build -j 1 -o threads=2 -D proofs
```

The [Isabelle distribution](https://isabelle.in.tum.de/website-Isabelle2025-2/installation.html) also provides the Docker image used by CI. The installed compiler does not need Isabelle. When editing decision generation, [check the emitted method against its source snapshot](VERIFICATION.md#check-the-emitted-decision). For population changes, run both [resource proofs](VERIFICATION.md#completion-for-every-finite-pool). The appointment example exercises the second proof and compares timestamps across events.

## Optional Node.js tools

JavaScript is confined to the editor and an example worker, including their tests. The compiler, verifier and generated application code are Scala. Neither optional tool is linked into the native executable.

After building `target/vow`, use Node.js 20 or later to test both tools. Only the [language server](editor/README.md) needs npm packages. The [worker test](examples/workers/transaction.test.mjs) starts a temporary HTTP server on the loopback interface.

```sh
npm ci --prefix editor --ignore-scripts
npm --prefix editor test
node --test examples/workers/*.test.mjs
```

## Releases

Pull requests and pushes to `main` run on Linux x86-64. The compiler branch `feat/vow-compiler`, manual validation and tags matching `v[0-9]*` add Linux ARM64 and macOS on Intel and Apple Silicon using [GitHub-hosted runners](https://docs.github.com/en/actions/reference/runners/github-hosted-runners). Every runner builds a native executable, tests generated applications, tests the editor and worker and checks the unpacked examples. On Linux x86-64, CI also checks [decision methods](VERIFICATION.md#check-the-emitted-decision), [assembled selectors](VERIFICATION.md#check-native-branch-selection) for both architectures and the [flow certificates](VERIFICATION.md#check-a-specific-flow). Bundled flows should finish under `--all-inputs --any-cases` with an exportable proof. Put failing examples in the driver tests.

The release job waits for all builds and proofs, verifies the archive checksums and uses [`gh release create --verify-tag`](https://cli.github.com/manual/gh_release_create) to publish the archives and their SHA-256 files for the existing tag. Only a matching tag push can publish a release. The [manual workflow](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#workflow_dispatch) becomes available when the workflow reaches the default branch.

## Where a change belongs

The compiler owns decision rules, the requirements for committing a transition and tests that a host can run. Keep database clients, schedulers and delivery code out of generated applications and release binaries. Use local files for simulation and replay. The [flow generator](modules/kernel/src/main/scala/vow/ScalaFlow.scala) and [host checks](modules/kernel/src/main/scala/vow/FlowChecks.scala) must work without the driver. When changing the commit contract, update the [host proofs](proofs/Host.thy) and test both a conforming host and a counterexample.

| Module | Responsibility |
| --- | --- |
| [syntax](modules/syntax/src/main/antlr4/Vow.g4) | ANTLR grammar and source locations. No business interpretation. |
| [kernel](modules/kernel/src/main/scala/vow/Verify.scala) | Name resolution, typed plans, verification, release comparison and Scala generation. Keep the kernel deterministic. |
| [driver](modules/driver/src/main/scala/vow/driver/Main.scala) | Command line, ASCII diagnostics, file ownership and publication. Use Cats Effect here for effects. |
| [arch](modules/arch/src/test/scala/vowfox/arch/ArchitectureTest.scala) | Dependency and source checks. Keep configuration out of the generated application. |

Run `sbt scalafixAll scalafmtAll scalafmtSbt` after editing Scala code. Concrete definitions must span multiple lines. The duplicate gate compares disjoint method bodies and blocks of at least five lines and 75 significant tokens. It rejects normalized edit similarity strictly above 0.8. No grandfathered pairs are allowed.

A change to the grammar needs a positive example and a failing one with a useful location. When changing a decision rule, test an existing case, the same event on a fresh case and a counterexample to the intended outcome. If a change can distinguish values that the verifier currently groups together, update the verifier and the [proof assumptions](VERIFICATION.md) before allowing the new syntax.

[JournalRules.scala](modules/kernel/src/main/scala/vow/JournalRules.scala) supplies the adjustment rules to both the simulator and generated decisions. The kernel build embeds the same source in the compiler. Edit that file directly and run the native checks after changes. Keep it self-contained and use only portable Scala.

## Check the documentation

The website uses the same guides and examples as the native bundles. Run these commands from a clean checkout with [uv](https://docs.astral.sh/uv/) installed. The archive command reads the current commit. To preview unpublished edits, copy the changed files into the same places under `target/guide` before building.

```sh
mkdir -p target/guide
git archive HEAD README.md CONTRIBUTING.md FLOWS.md JOURNAL.md LANGUAGE.md VERIFICATION.md \
  editor/README.md examples proofs modules/arch/src modules/driver/src modules/kernel/src modules/syntax/src |
  tar -xf - -C target/guide
uv run --no-project --with 'mkdocs==1.6.1' --with 'mkdocs-material==9.7.1' \
  --with 'pymdown-extensions==14.0' --with 'pygments==2.21.0' mkdocs build --strict
```

For a live preview, replace `build --strict` with `serve` in the uv command. The documentation job validates the site on every pull request. After the checks pass on `main`, [GitHub Pages](https://docs.github.com/en/pages/getting-started-with-github-pages/using-custom-workflows-with-github-pages) publishes the checked site. Publishing a compiler binary requires a separate version tag.

Run [Amiss](https://github.com/HardMax71/amiss/releases) against staged changes from the repository root. The following command uses the v0.36.0 CLI in a SHA-1 checkout.

```sh
amiss check --repo . --object-format sha1 --base "$(git rev-parse HEAD)" --index --profile enforce
```

Read each flagged paragraph alongside the change it references. Also run the documented commands in the extracted bundle. A valid link cannot tell you whether the example still gives the stated result.

## Earlier releases

The earlier REST generator is available in Git history at `ee3dfcf8`. Its proofs, fixtures and deployment contracts apply to the previous language. Keep its assumptions out of the edition 1 kernel.
