# Deploy the docs and playground

The site runs as a standalone Next.js app. The playground starts the native CLI inside the same
container. The standard image supports checks, verification, inspection and project generation. It
can show a Dafny contract. Sending a body to a provider for verification needs a separate Dafny
installation, which the standard image omits.

For local editing, follow the [live preview instructions](../README.md#documentation). The dev
server can use the JVM classpath from sbt. Set `VOWFOX_BIN` to test a specific executable or
`DAFNY_BIN` to select a local verifier before starting the server.

## Build the image locally

Run from the repository root. Choose a published tag that contains `vowfox-linux-amd64.tar.gz` or
use `latest` once that archive is available.

```bash
docker build --platform linux/amd64 -f deploy/Dockerfile \
  --build-arg VOWFOX_VERSION=latest -t vowfox-site:dev .
docker run --rm -p 127.0.0.1:8080:8080 vowfox-site:dev
```

Check [health](http://127.0.0.1:8080/api/health) and then
[verify the library example](http://127.0.0.1:8080/playground?example=library-loans&mode=verify).
The health endpoint checks the server. Running the example also exercises the CLI.

## Release flow

The [site workflow](../.github/workflows/deploy-fly.yml) installs the docs dependencies, checks the
recorded CLI output and builds the site. Pull requests end after validation. On a matching push to
`main` the workflow looks for the Linux archive in the latest release. It waits for the release
workflow if that archive is missing.

[Release Please](../.github/workflows/release-please.yml) calls the native and container workflows
on a new release. Once the native archives are uploaded,
[the native workflow](../.github/workflows/native.yml) calls the site workflow with the release tag.
A manual site run can select another compatible CLI tag. The site source comes from the workflow
checkout.

[fly.toml](../fly.toml) targets `vowfox-site`. Before the first deployment, confirm that the app
exists in the intended Fly organization and that `FLY_API_TOKEN` can deploy to it from the
`docs-prod` environment. Changing the config does not provision an app or move an existing hostname.
Test the public playground before changing external links.
