<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="assets/logo-dark.svg" />
    <img src="assets/logo.svg" alt="Vowfox" width="540" />
  </picture>
</p>

<h1 align="center">Vowfox</h1>

<p align="center">Check service rules and generate a REST project from a <code>.spec</code> file.</p>

<p align="center">
  <a href="https://github.com/HardMax71/vowfox/actions/workflows/ci.yml"><img src="https://img.shields.io/github/actions/workflow/status/HardMax71/vowfox/ci.yml?branch=main&label=CI" alt="CI" /></a>
  <a href="https://github.com/HardMax71/vowfox/actions/workflows/isabelle-build.yml"><img src="https://img.shields.io/github/actions/workflow/status/HardMax71/vowfox/isabelle-build.yml?branch=main&label=Isabelle%2FHOL" alt="Isabelle/HOL soundness" /></a>
  <a href="https://github.com/HardMax71/vowfox/releases"><img src="https://img.shields.io/github/v/release/HardMax71/vowfox?label=release" alt="Latest release" /></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/HardMax71/vowfox" alt="License" /></a>
  <a href="https://deepwiki.com/HardMax71/vowfox"><img src="https://deepwiki.com/badge.svg" alt="Ask DeepWiki" /></a>
</p>

Vowfox checks rules about what a service can do and how its state changes. It generates a REST
project with models, handlers, migrations, an OpenAPI description and conformance tests. Choose
Python with FastAPI, Go with chi or TypeScript with Express. Each works with PostgreSQL, SQLite and
MySQL.

Try [the library example](docs/public/examples/library-loans.spec) from the repository root.

```bash
sbt "cli/run check docs/public/examples/library-loans.spec"
sbt "cli/run verify docs/public/examples/library-loans.spec"
sbt "cli/run compile --framework fastapi --db sqlite --out library docs/public/examples/library-loans.spec"
```

Read `library/app/services/loan.py`. Lookup and deletion have bodies. Borrowing needs an
implementation. Review the [wire contract](docs/content/docs/targets/fastapi.mdx) and test the
running service separately from verification of the spec.

## Documentation

Start with the [introduction](docs/content/docs/index.mdx) or browse the
[documentation source](docs/content/docs/). To run the site with live reload and the local
playground, use Node 22.12 or newer and JDK 21.

```bash
sbt "show cli/Runtime/fullClasspath"
cd docs
npm ci
npm run dev -- --hostname 127.0.0.1
```

Open [the playground](http://127.0.0.1:3000/playground). Set `VOWFOX_BIN` to the absolute path of a
native CLI to run that build instead.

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
