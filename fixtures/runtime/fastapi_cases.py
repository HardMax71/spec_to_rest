import os
import secrets
import shutil
import subprocess
import tempfile
from pathlib import Path


def run_cases():
    fixtures = Path(__file__).resolve().parent
    root = fixtures.parents[1]
    cases = [spec for spec in sorted(fixtures.glob("*.spec")) if spec.with_suffix(".py").is_file()]
    if not cases:
        raise RuntimeError("No matching FastAPI .spec and .py fixture pairs")
    env = dict(os.environ)
    env.pop("VIRTUAL_ENV", None)
    env.pop("PYTHONPATH", None)
    classpath = subprocess.check_output(
        ["sbt", "-batch", "--error", "export cli/Runtime/fullClasspath"], cwd=root,
        text=True, env=env,
    ).strip().splitlines()[-1]
    for spec in cases:
        with tempfile.TemporaryDirectory() as output:
            print(f"Testing generated API for {spec.name}", flush=True)
            subprocess.run(
                ["java", "-cp", classpath, "vowfox.cli.Main", "compile", str(spec),
                 "--framework", "fastapi", "--db", "sqlite", "--out", output, "--no-tests"],
                cwd=root, env=env, check=True,
            )
            script = Path(shutil.copy(spec.with_suffix(".py"), output))
            env["JWT_SECRET"] = secrets.token_hex(32)
            env["DATABASE_URL"] = "sqlite+aiosqlite:///./fixture.db"
            for command in [
                ["alembic", "upgrade", "head"],
                ["python", script.name],
                ["alembic", "downgrade", "base"],
            ]:
                subprocess.run(
                    ["uv", "run", "--all-extras", *command], cwd=output,
                    env=env, check=True, timeout=120,
                )


if __name__ == "__main__":
    run_cases()
