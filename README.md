<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/logo-dark.svg" />
    <img src="assets/logo.svg" alt="Vowfox" width="540" />
  </picture>
</p>

<h1 align="center">Vowfox</h1>

<p align="center">Compile formal behavioral specs (<code>.spec</code> DSL) into verified REST services.</p>

<p align="center">
  <a href="https://github.com/HardMax71/vowfox/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/HardMax71/vowfox/ci.yml?branch=main&label=CI" alt="CI" /></a>
  <a href="https://github.com/HardMax71/vowfox/actions/workflows/isabelle-build.yml"><img src="https://img.shields.io/github/actions/workflow/status/HardMax71/vowfox/isabelle-build.yml?branch=main&label=Isabelle%2FHOL" alt="Isabelle/HOL soundness" /></a>
  <a href="https://github.com/HardMax71/vowfox/releases"><img src="https://img.shields.io/github/v/release/HardMax71/vowfox?label=release" alt="Latest release" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/HardMax71/vowfox" alt="License" /></a>
  <a href="https://deepwiki.com/HardMax71/vowfox"><img src="https://deepwiki.com/badge.svg" alt="Ask DeepWiki" /></a>
</p>

Given a `.spec` file describing entities, operations, invariants, and preconditions, Vowfox runs a
Z3-backed verification pass against the spec itself and, if verification passes, generates a
complete, runnable service: models, schemas, routers, migrations, Docker / docker-compose / Makefile
/ CI workflow, and an OpenAPI 3.1 document. Three target stacks are supported (Python/FastAPI,
Go/chi, TypeScript/Express), each across PostgreSQL, SQLite, and MySQL.

The `verify` command is **mechanically validated in Isabelle/HOL**: a zero-`sorry` soundness
meta-theorem ties the SMT translator to the spec's denotational semantics, and the Scala translator
is code-extracted from that proof rather than hand-written. Every target additionally gets a native
conformance suite in its own language by default (pass `--no-tests` to opt out): pytest +
Hypothesis + Schemathesis / Vitest + fast-check / `go test` + rapid, single-sourced from the spec
with the Python path held byte-identical as a differential oracle.

## Documentation

Read the [Vowfox documentation](https://spec-to-rest-site.fly.dev/), try the
[playground](https://spec-to-rest-site.fly.dev/playground), or browse the
[documentation source](docs/content/docs/).

- [Install](docs/content/docs/install.mdx): native binary, Docker image, GitHub Action, build from
  source
- [Spec language reference](docs/content/docs/spec-language.mdx)
- [CLI reference](docs/content/docs/cli.mdx): every subcommand, flags, exit codes
- [Architecture](docs/content/docs/design/architecture.mdx): compiler internals and module layout
- [Verification](docs/content/docs/pipelines/verification/index.mdx) and
  [translator soundness](docs/content/docs/research/translator_soundness/theorem.md)
- [Test generation](docs/content/docs/pipelines/test-generation/index.mdx): native multi-target
  conformance

## License

MIT. See [LICENSE](LICENSE).
