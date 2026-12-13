# Contributing

## Branch names and PR titles

Both are gated by the required `check-branch-name` job (`.github/workflows/branch-name.yml`,
token-free):

- Branch: `<type>/<slug>`, e.g. `refactor/decouple-model-schema`.
- PR title: a [Conventional Commit](https://www.conventionalcommits.org/), e.g.
  `refactor: decouple model from schema`.

`<type>` is one of `feat`, `fix`, `docs`, `chore`, `refactor`, `perf`, `ci`, `build`, `test`,
`style`, `revert` (`feature/` is accepted as an alias of `feat`). The repo squash-merges with the
**PR title as the commit subject**, and release-please builds `CHANGELOG.md` from those
Conventional-Commit subjects, so a non-conventional title is silently dropped from the release
notes. `feat` / `fix` / `refactor` / `perf` / `docs` are surfaced in the changelog; `chore` / `ci` /
`build` / `test` / `style` go to hidden sections. Bot branches (`dependabot/...`,
`release-please--...`) are exempt.

## Continuous integration

Every PR runs the meta checks (`check-branch-name`, `actionlint`, `zizmor`). The target builds
(`go-build` / `python-build` / `ts-build`) and `isabelle-build` are path-filtered to the sources
they cover, so they only run when those paths change.

The heavy Scala checks (`build-and-test`, which does compile + scalafmt + scalafix + the full test
suite; the `z3` / `cvc5` / `alloy` cross-checks; and `coverage`) are required, but they are skipped
on docs-only PRs (changes confined to `docs/**`). A small reusable workflow
(`.github/workflows/changes.yml`) detects whether the change set reaches outside `docs/`, and the
heavy jobs gate on its output. A required job skipped this way reports as "Skipped", which GitHub
counts as passing, so a docs-only PR shows those checks greyed out and still merges. That is
expected, not a failure. The gate fails open: if detection cannot run, the full suite runs anyway.

Pushing a new commit to a PR cancels that PR's in-progress runs (`concurrency` with
`cancel-in-progress`); pushes to `main` always run to completion.

## Scala source quality

`sbt sourceQuality` scans the hand-written Scala sources under each module’s `src/main/scala` and
`src/test/scala`, including benchmarks. It skips directories named `generated`. It reports every
violation and fails until both counts reach zero.

- Put a concrete method's body on the next line if the entire definition fits on one line. The check
  starts at `def`, so a preceding annotation doesn't count as part of the signature. It covers
  private, local, inline, extension and overriding methods and secondary constructors. Abstract
  declarations and lambdas are allowed.
- Share repeated logic when two disjoint method bodies or nested blocks score above 80% similarity.
  Each must span at least five lines and contain at least 100 tokens. The score is one minus the
  number of token insertions, deletions and substitutions divided by the longer block's token count.
  The check ignores whitespace and comments, preserves names and literals, and accepts exactly 80%.
  It compares blocks across modules and between production and tests.

During cleanup, `build-and-test` compares the entire tree with the PR base or the previous push. Run
the same check locally with `sbt "sourceQuality ../base-checkout"`, where the directory contains the
base revision's `modules/`. Existing findings match by relative file path and token content. Moving
an unchanged method within a file is fine. Adding another copy, changing the tokens of a matching
block or moving it to another file requires a fix. Removing an unrelated violation cannot offset a
new one. There is no checked-in baseline.

Use the two locations in each report to decide what the code has in common. Keep differences such as
target-specific escaping and error behavior explicit. Parameterize repeated tests with distinct
inputs and expected results. The separate duplication report also catches repeated fragments that
cross block boundaries.

Scalafix also rejects unused rule suppressions. Check suppressions with the full
`sbt "scalafixAll --check"` ruleset so a rule omitted from a partial run is not mistaken for one
that no longer applies.

## Architecture enforcement

The module dependency graph in `build.sbt` (`dependsOn`) _is_ the architecture: an illegal
cross-module import won't compile. On top of that, [`modules/arch`](modules/arch) is a test-only
module whose [ArchUnit](https://www.archunit.org/) test (`ArchitectureTest`) turns the architecture
into an **explicit, executable spec** and catches what the build graph alone can't.

`sbt arch/test` asserts, against every module's compiled bytecode:

- module layering, a `layeredArchitecture` mirroring the `dependsOn` graph (each module may only be
  accessed by its declared dependents);
- package-level cycle freedom (sbt only forbids _module_ cycles);
- `verify` (the trusted soundness core) depends on no downstream layer;
- `convention` does not reach into downstream layers (so it can't re-accrete into a grab-bag).

When you add a module or change a `dependsOn`, update the `layeredArchitecture` rule in
`ArchitectureTest.scala` (the `.layer(...)` definitions and the `.mayOnlyBeAccessedByLayers(...)`
lists), or `arch/test` will fail. Those lists are **production** dependents only: the test analyzes
main bytecode (`DO_NOT_INCLUDE_TESTS`), so a test-scope dependency (e.g. `convention % Test`) is
_not_ an accessor and must not be listed.

## Dependency updates

Two bots own the update PR stream, split by ecosystem:

- Dependabot (`.github/dependabot.yml`) covers GitHub Actions and the `/docs` npm workspace. Weekly
  cadence, grouped per ecosystem.
- scala-steward (`.scala-steward.conf`, `.github/workflows/scala-steward.yml`) covers sbt:
  `build.sbt` library deps, `project/plugins.sbt`, and `project/build.properties`. Weekly cron
  (Mondays, 08:00 UTC) plus `workflow_dispatch` for ad-hoc runs.

The domains don't overlap (Dependabot never sees sbt; scala-steward never sees GHA), so the two-bot
setup doesn't produce duplicate PRs. The decision and trade-off vs Renovate is recorded on issue
#163.

### Grouping rationale

Three sbt families are grouped so a single PR bumps all sibling artifacts together:

- `circe` (`io.circe:*`): `circe-core`, `circe-generic`, `circe-parser` share a version pin
  (`circeVersion` in `build.sbt`); split bumps wedge compilation.
- `alloy` (`org.alloytools:*`): `alloy.application`, `alloy.core`, `pardinus.core`,
  `pardinus.native` likewise share `alloyVersion` and ship as one upstream release.
- `munit` (artifact `munit*`): `munit` and `munit-cats-effect` are separate group IDs but version in
  lockstep with Cats Effect / munit releases; grouping by artifact glob covers both.

Pre-releases (`-RC`, `-M`, `-alpha`, `-beta`) are filtered out; we only track stable.

### Token

scala-steward runs with the workflow's default `GITHUB_TOKEN`. Trade-off: PRs created by
`GITHUB_TOKEN` do **not** trigger downstream workflows (GitHub's loop-protection rule). Concretely,
when a steward PR lands, the `CI`, `native`, and `quality` workflows will not run automatically on
it.

To run CI on a steward PR, the reviewer pushes an empty commit (or closes and reopens the PR):

```bash
gh pr checkout <PR-number>
git commit --allow-empty -m "ci: trigger"
git push
```

The trade-off is intentional: this avoids provisioning a fine-grained PAT or GitHub App for a
low-volume bot. If the manual step becomes annoying, swap `secrets.GITHUB_TOKEN` for a fine-grained
PAT (`contents:write` + `pull-requests:write`, scoped to this repo).
