# Build from source

Build from source to change the compiler or test an unreleased feature. Run the commands from the repository root. To work with released features, [download the compiler](install.md#install-the-compiler).

## Choose a build

| Goal | Tools | Command |
| --- | --- | --- |
| Build `target/vow` and its runtime | JDK 21 with jpackage, sbt | `sbt driver/distribution` |
| Run the checks during development after packaging | JDK 21, sbt | `PATH="$PWD/target/tools:$PATH" sbt validate` |
| Test the compiler and native applications as CI does | JDK 21, sbt, Scala CLI and [Clang](https://scala-native.org/en/stable/user/setup.html) | `PATH="$PWD/target/tools:$PATH" sbt -Dvow.package=target/vow driver/distribution validate` |

Set `JAVA_HOME` to the selected JDK and put its `bin` directory on `PATH`. The project pins Scala 3.6.3 and sbt 1.10.7. Keep generated Scala portable and free of Java-specific APIs.

For the native tests, check that `clang --version` and `clang++ --version` work in the same shell as sbt. If your system only exposes versioned names such as `clang-18`, add the directory containing the unversioned tools to `PATH`. On Debian with LLVM 18, use `export PATH="/usr/lib/llvm-18/bin:$PATH"`.

`validate` runs formatting, import, duplication, architecture and test checks. Scala warnings fail the build, including tests and generated applications. The ordinary test run compiles the examples against the standard library and runs them in a separate JVM. After changing code generation, run the native checks too.

Use named fields for values that travel between compiler stages. Destructure a local pair where you use it, for example `val (actor, event) = entry`. The [source checks](../modules/arch/src/test/scala/vowfox/arch/SourceQuality.scala) flag numbered reads such as `entry._2` in Scala sources and tests.

## Verification tools

The distribution build in `project/Distribution.scala` downloads [Z3 4.15.4](https://github.com/Z3Prover/z3/releases/tag/z3-4.15.4) for the build machine and [TLA+ tools 1.7.4](https://github.com/tlaplus/tlaplus/releases/tag/v1.7.4). It checks both SHA-256 digests before packaging. Use Linux x86-64, Linux ARM64 or Apple Silicon.

[JDK 21 jpackage](https://docs.oracle.com/en/java/javase/21/jpackage/support-application-features.html) creates two launchers that share a trimmed runtime. The compiler calls the bundled Z3 and TLC directly. Both work offline with an empty `PATH`. For tests run from sbt, put `target/tools` first on `PATH` as shown above. Z3 receives numbered variables and constraints. TLC reads a temporary model with numbered states.

## Change the decision compiler

Edit the theories under [proofs](../proofs/ROOT). Run the following with Isabelle2025-2. The build rechecks the theorems and writes the Scala export. Include the updated [export](../proofs/generated/DecisionCore.scala) in the same change. CI reproduces it and compares the bytes. A normal Scala build uses the checked-in export and adds its package declaration.

```sh
isabelle build -e -j 1 -o threads=2 -D proofs
PATH="$PWD/target/tools:$PATH" sbt validate
```

## Add a regression test

- **Process change.** Put a `.vow` example in `examples/` or the driver's test resources. The suite compares consecutive versions. For a schema change, add a mapping with matching version numbers beside them. Duplicate or unmatched mappings fail.
- **Library change.** Keep versioned libraries under the process directory. Inspect each importing process and commit its reviewed `.vow.lock`. Tests never refresh locks. Keep LF line endings because hashes include the original bytes.
- **Application change.** Add `NameDemo.scala` under `examples/` with a matching `object NameDemo`, a `main` method and assertions. Add the expected output to [TestApps.expected](../modules/driver/src/test/resources/TestApps.expected) in filename order.

The suite builds the latest version of each module and process with its converter, calls each suite's `verify()` and runs the demos. Both backends must give the same output. Native tests run without Java on `PATH`.

## Where a change belongs

The compiler owns decision rules, the requirements for committing a transition and tests that a host can run. Keep database clients, schedulers and delivery code out of generated applications and release binaries. Use local files for simulation and replay. The [flow generator](../modules/kernel/src/main/scala/vow/ScalaFlow.scala) and [host checks](../modules/kernel/src/main/scala/vow/FlowChecks.scala) must work without the driver. When changing the commit contract, update the [host proofs](../proofs/Host.thy) and test both a conforming host and a counterexample.

| Module | Responsibility |
| --- | --- |
| [syntax](../modules/syntax/src/main/antlr4/Vow.g4) | ANTLR grammar and source locations. No business interpretation. |
| [kernel](../modules/kernel/src/main/scala/vow/Verify.scala) | Name resolution, typed plans, verification, release comparison and Scala generation. Keep the kernel deterministic. |
| [driver](../modules/driver/src/main/scala/vow/driver/Main.scala) | Command line, ASCII diagnostics, file ownership and publication. Use Cats Effect here for effects. |
| [arch](../modules/arch/src/test/scala/vowfox/arch/ArchitectureTest.scala) | Dependency and source checks. Keep configuration out of the generated application. |

Run `sbt scalafixAll scalafmtAll scalafmtSbt` after editing Scala code. Concrete definitions must span multiple lines. The duplicate gate compares disjoint method bodies and blocks of at least five lines and 75 significant tokens. It rejects normalized edit similarity strictly above 0.8. No grandfathered pairs are allowed.

For grammar changes, add a passing example and an error with a useful source location. For a decision rule, test the same event on a fresh and an existing case, plus a counterexample. If the rule distinguishes inputs that the [checker groups together](decision-checks.md#why-the-input-space-is-finite), update the verifier and its proof assumptions first.

[JournalRules.scala](../modules/kernel/src/main/scala/vow/JournalRules.scala) supplies the adjustment rules to both the simulator and generated decisions. The kernel build embeds the same source in the compiler. Edit that file directly and run the native checks after changes. Keep it self-contained and use only portable Scala.

## Coverage and proofs

Pull requests and builds on `main` reuse downloaded Scala dependencies, Z3 and TLC archives, npm packages and uv packages. The build rechecks the solver checksums and runs the tests and proofs each time. Release tags skip these dependency caches.

For coverage, run `sbt coverage test coverageAggregate` in a fresh checkout. CI requires at least 85% statement and 75% branch coverage. Build a release binary separately without instrumentation. For the proofs, use Isabelle2025-2.

```sh
isabelle build -j 1 -o threads=2 -D proofs
```

The [Isabelle distribution](https://isabelle.in.tum.de/website-Isabelle2025-2/installation.html) also provides the Docker image used by CI. The installed compiler does not need Isabelle. When editing decision generation, [check the emitted method against its source snapshot](code-checks.md#check-the-emitted-decision). For population changes, run both [resource proofs](flow-checks.md#completion-for-every-finite-pool). The appointment example exercises the second proof and compares timestamps across events.

## Optional Node.js tools

The editor, example worker and website use JavaScript. The Scala compiler and generated applications run independently of Node.js.

Build `target/vow` first and use Node.js 20 or later. The following commands install npm dependencies for the [editor](../editor/README.md#connect-your-editor). The [worker test](../examples/workers/transaction.test.mjs) uses built-in modules and starts a temporary HTTP server on the loopback interface.

```sh
npm ci --prefix editor --ignore-scripts
npm --prefix editor test
node --test examples/workers/*.test.mjs
```

## Check the documentation

Edit each guide once in Markdown. The site, the Markdown links in its footer and the release archive use the same sources. The build creates `llms.txt` from the navigation in `mkdocs.yml`. Add new guides there and keep paths to examples relative to the source file.

The site reads the same grammar and examples as the release archive. From the repository root, build `target/vow` and start the preview with Node.js 20 or later and [uv](https://docs.astral.sh/uv/).

```sh
npm ci --prefix website --ignore-scripts
npm --prefix website run build
uv run --project website --locked -m mkdocs serve
```

Open [the local site](http://127.0.0.1:8000/vowfox/). Guides, templates and examples reload on save. Run `npm --prefix website run watch` in a second terminal to reload the playground when its JavaScript, styles or grammar changes. Restart the preview after changing the Python hooks. To use an unpacked release, run `export VOW_BIN="$PWD/vow"` before starting the server.

The playground uses CodeMirror and Web Awesome. Switch examples to keep separate drafts in the current page. **Check** sends the current file to the server. **Generate Scala** returns the generated sources and tests. The server runs only `vow check` and `vow build` in temporary directories. It never runs the generated Scala. Use sample data and limit each file to 32 KiB. Each server process accepts two simultaneous runs with a 15-second timeout.

The website uses one uv project. Its default environment includes the documentation tools. The Fly image installs only the server dependencies. Run these checks from the repository root.

```sh
uv run --project website --locked --no-dev -m unittest website.test_playground
uv run --project website --locked -m mkdocs build --strict
```

To change a Python dependency, use `uv add --project website`. Include `--dev` for documentation tools. Commit `website/pyproject.toml` and `website/uv.lock` together. The `--locked` checks fail if the manifest and lockfile disagree.

CI publishes the static build to [GitHub Pages](https://docs.github.com/en/pages/getting-started-with-github-pages/using-custom-workflows-with-github-pages) after checks pass on `main`. The [public playground](https://hardmax71.github.io/vowfox/playground/) sends checks and builds to `https://vowfox-site.fly.dev/api/compile`. The [Fly playground](https://vowfox-site.fly.dev/playground/) and the local preview use their own `/api/compile`. If the Pages domain changes, update the browser and server origins together.

### Test the Fly image locally

Build the Linux x86-64 compiler on Linux x86-64 first. The image includes its private runtime and the static site at the domain root. Run these commands from the repository root to test on port 8080.

```sh
VOW_SITE_URL=https://vowfox-site.fly.dev/ uv run --project website --locked -m mkdocs build --strict
docker build -f website/Dockerfile -t vowfox-site:preview .
docker run --rm -p 127.0.0.1:8080:8080 --memory 1g --cpus 2 vowfox-site:preview
```

`fly.toml` configures the service and its health check. The machine stops when idle, so the first request can take a few seconds. After a compiler or API change, rebuild the bundle and site above and deploy the image separately with `fly deploy --local-only --ha=false`. Check the example and generate Scala from both playgrounds. Publishing a compiler release does not update the running service.

### Check for documentation drift

Run [Amiss](https://github.com/HardMax71/amiss/releases) against staged changes from the repository root. The following command uses the v0.36.0 CLI in a SHA-1 checkout.

```sh
amiss check --repo . --object-format sha1 --base "$(git rev-parse HEAD)" --index --profile enforce
```

Read each flagged paragraph alongside the change it references. Also run the documented commands in the extracted bundle. A valid link cannot tell you whether the example still gives the stated result.

## Submit a change

Use a branch such as `fix/timeout-diagnostic` and a Conventional Commits title such as `fix: show the failing deadline`. The pull request check validates both. Use a short description of the behavior change and link the relevant issue.

## Releases

Pull requests, pushes to `main`, version tags and manual builds use the same [GitHub-hosted runners](https://docs.github.com/en/actions/reference/runners/github-hosted-runners) for Linux x86-64, Linux ARM64 and macOS on Apple Silicon. Every runner packages the compiler, tests generated applications, tests the editor and worker and checks the unpacked examples.

On Linux x86-64, CI also checks [decision methods](code-checks.md#check-the-emitted-decision), [assembled selectors](code-checks.md#check-native-branch-selection) for both architectures and the [flow certificates](flow-checks.md#check-a-specific-flow). Bundled flows should finish under `--all-inputs --any-cases` with an exportable proof. Put failing examples in the driver tests.

The release job waits for all builds and proofs, verifies the archive checksums and uses [`gh release create --verify-tag`](https://cli.github.com/manual/gh_release_create) to publish the archives and their SHA-256 files for the existing tag. Only a matching tag push can publish a release. A [manual run](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#workflow_dispatch) builds and tests the project without creating a release.

## Earlier releases

The [earlier REST generator](https://github.com/HardMax71/vowfox/tree/ee3dfcf8) used `.spec` files. Rewrite each decision in `.vow` to use edition 1. Its proofs, fixtures and deployment contracts apply to the previous language. Keep its assumptions out of the edition 1 kernel.
