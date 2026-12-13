ARG VOWFOX_VERSION=latest

FROM node:22-bookworm-slim AS web-build
# /repo layout mirrors the source tree so run-cli-snippets.mjs's `REPO_ROOT = path.resolve(docs, "..")` resolves.
WORKDIR /repo
COPY docs/package.json docs/package-lock.json ./docs/
WORKDIR /repo/docs
# --ignore-scripts: package.json's postinstall (fumadocs-mdx) needs content/ which isn't COPY'd yet.
RUN npm ci --ignore-scripts

WORKDIR /repo
COPY docs/        ./docs/
COPY fixtures/spec ./fixtures/spec
COPY modules/ ./modules/
COPY build.sbt README.md ./

WORKDIR /repo/docs
ENV NEXT_TELEMETRY_DISABLED=1
RUN npm run postinstall && npm run build

FROM debian:bookworm-slim AS cli-fetch
ARG VOWFOX_VERSION
RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates curl tar \
 && rm -rf /var/lib/apt/lists/* \
 && mkdir -p /opt \
 && if [ "$VOWFOX_VERSION" = "latest" ]; then \
      URL="https://github.com/HardMax71/vowfox/releases/latest/download/vowfox-linux-amd64.tar.gz"; \
    else \
      URL="https://github.com/HardMax71/vowfox/releases/download/${VOWFOX_VERSION}/vowfox-linux-amd64.tar.gz"; \
    fi \
 && curl -fL "$URL" | tar -xz -C /opt \
 && chmod +x /opt/vowfox

FROM node:22-bookworm-slim
ARG VOWFOX_VERSION
LABEL org.opencontainers.image.source="https://github.com/HardMax71/vowfox" \
      org.opencontainers.image.title="Vowfox docs + playground" \
      org.opencontainers.image.version="${VOWFOX_VERSION}"

RUN apt-get update \
 && apt-get install -y --no-install-recommends ca-certificates libstdc++6 zlib1g tini \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system --gid 65532 nonroot \
 && useradd  --system --uid 65532 --gid nonroot --home /tmp --shell /sbin/nologin nonroot

WORKDIR /app
COPY --from=cli-fetch /opt/vowfox                  /usr/local/bin/vowfox
COPY --from=web-build /repo/docs/.next/standalone        /app/
COPY --from=web-build /repo/docs/.next/static            /app/.next/static
COPY --from=web-build /repo/docs/public                  /app/public

ENV PORT=8080 \
    HOSTNAME=0.0.0.0 \
    NODE_ENV=production \
    NEXT_TELEMETRY_DISABLED=1 \
    NO_COLOR=1 \
    VOWFOX_BIN=/usr/local/bin/vowfox

EXPOSE 8080
USER nonroot
ENTRYPOINT ["/usr/bin/tini", "--"]
CMD ["node", "server.js"]
