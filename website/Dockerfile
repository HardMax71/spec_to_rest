FROM ghcr.io/astral-sh/uv:0.11.14 AS uv
FROM python:3.13.18-slim-trixie

WORKDIR /app
COPY website/runtime.txt website/
RUN --mount=from=uv,source=/uv,target=/bin/uv \
    --mount=type=cache,target=/root/.cache/uv \
    uv pip install --system --link-mode=copy -r website/runtime.txt
COPY website/playground.py website/server.py website/
COPY target/site/ target/site/
COPY target/runtime/ target/runtime/
ENV VOW_BIN=/app/target/runtime/vow/bin/vow
USER 65534:65534
RUN "$VOW_BIN" --help > /dev/null
EXPOSE 8080
CMD ["gunicorn", "--no-control-socket", "--bind", "0.0.0.0:8080", "--threads", "6", "website.server:application"]
