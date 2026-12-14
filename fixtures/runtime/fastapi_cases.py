"""Exercise one emitted project from FastApiRuntimeTest in an isolated database."""

import io
import os
import secrets
import shutil
import subprocess
import sys
import tempfile
import zipfile
from contextlib import contextmanager
from pathlib import Path


@contextmanager
def database(dialect, root):
    if dialect == "sqlite":
        yield "sqlite+aiosqlite:///./fixture.db"
        return
    bindir = Path(subprocess.check_output(["pg_config", "--bindir"], text=True, timeout=10).strip())
    data = root / "pgdata"
    subprocess.run([bindir / "initdb", "-D", data, "-A", "trust", "--locale=C", "-E", "UTF8"],
                   check=True, stdout=subprocess.DEVNULL, timeout=30)
    # Private Unix socket only. Never connect to a developer's PostgreSQL instance.
    control = [bindir / "pg_ctl", "-D", data, "-l", root / "server.log", "-w"]
    subprocess.run([*control, "-o", f"-h '' -k {root}", "start"], check=True, timeout=30)
    try:
        yield f"postgresql+asyncpg:///postgres?host={root}"
    finally:
        subprocess.run([*control, "-m", "fast", "stop"], check=True, timeout=30)


def run(name, dialect, root):
    project = root / "project"
    with zipfile.ZipFile(io.BytesIO(sys.stdin.buffer.read())) as archive:
        archive.extractall(project)
    script = Path(shutil.copy(Path(__file__).with_name(f"{name}.py"), project))
    env = dict(os.environ)
    env.pop("VIRTUAL_ENV", None)
    env.pop("PYTHONPATH", None)
    env["JWT_SECRET"] = secrets.token_hex(32)

    def invoke(*args):
        subprocess.run(args, cwd=project, env=env, check=True, timeout=120)

    if shutil.which("uv"):
        invoke("uv", "sync", "--all-extras")
    else:
        invoke(sys.executable, "-m", "venv", ".venv")
        invoke(".venv/bin/python", "-m", "pip", "install", "-q", ".", "httpx>=0.28,<1")
    with database(dialect, root) as url:
        env["DATABASE_URL"] = url
        invoke(".venv/bin/alembic", "upgrade", "head")
        invoke(".venv/bin/python", script.name)
        invoke(".venv/bin/alembic", "downgrade", "base")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as temporary:
        run(sys.argv[1], sys.argv[2], Path(temporary))
