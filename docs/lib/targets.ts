import { execFile } from "node:child_process";
import { readFile } from "node:fs/promises";
import { join } from "node:path";
import { promisify } from "node:util";

const execFileP = promisify(execFile);

export const cliEnv = {
  NODE_ENV: process.env.NODE_ENV,
  HOME: "/tmp",
  LANG: "C.UTF-8",
  PATH: process.env.NODE_ENV === "development" ? process.env.PATH : "/usr/local/bin:/usr/bin:/bin",
  DAFNY_BIN: process.env.DAFNY_BIN,
  DOTNET_ROOT: process.env.DOTNET_ROOT,
  NO_COLOR: "1",
  VOWFOX_SINGLE_FILE: "1",
};

let dafny: Promise<boolean> | undefined;
export function hasDafny() {
  return dafny ??= execFileP(cliEnv.DAFNY_BIN || "dafny", ["--version"], {
    env: cliEnv, timeout: 5000,
  }).then(() => true, () => {
    dafny = undefined;
    return false;
  });
}

// The deployment image supplies a native binary. In a checkout, use sbt's
// classpath export so the playground runs the same compiler as the CLI.
export async function cliCommand(args: readonly string[]) {
  const binary = process.env.VOWFOX_BIN;
  if (!binary && process.env.NODE_ENV === "development") {
    const streams = join(process.cwd(), "../modules/cli/target/streams/runtime");
    for (const key of ["fullClasspath", "fullClasspathAsJars"]) {
      const file = join(streams, key, "_global/streams/export");
      const cp = await readFile(/* turbopackIgnore: true */ file, "utf8").catch(() => "");
      if (cp.trim()) return { command: "java", args: ["-cp", cp.trim(), "vowfox.cli.Main", ...args] };
    }
  }
  return { command: binary || "/usr/local/bin/vowfox", args: [...args] };
}

export interface Targets {
  frameworks: string[];
  dbs: string[];
  languages: string[];
}

const FALLBACK: Targets = {
  frameworks: ["chi", "express", "fastapi"],
  dbs: ["mysql", "postgres", "sqlite"],
  languages: ["go", "python", "ts"],
};

let cached: Targets | null = null;
let inflight: Promise<Targets> | null = null;

export async function loadTargets(): Promise<Targets> {
  if (cached) return cached;
  if (inflight) return inflight;
  inflight = (async () => {
    try {
      const cli = await cliCommand(["compile", "--help"]);
      const { stdout } = await execFileP(cli.command, cli.args, {
        timeout: 5_000,
        env: cliEnv,
      });
      const parsed = parseHelp(stdout);
      cached = parsed.frameworks.length && parsed.dbs.length && parsed.languages.length
        ? parsed
        : FALLBACK;
      return cached;
    } catch {
      cached = FALLBACK;
      return cached;
    } finally {
      inflight = null;
    }
  })();
  return inflight;
}

export function parseHelp(text: string): Targets {
  return {
    frameworks: pickList(text, /framework:\s*([^\n]+)/i),
    dbs: pickList(text, /database:\s*([^\n]+)/i),
    languages: pickList(text, /language:\s*([^\n]+)/i),
  };
}

function pickList(text: string, re: RegExp): string[] {
  const m = text.match(re);
  if (!m) return [];
  return m[1]
    .split(",")
    .map((s) => s.trim())
    .filter((s) => /^[a-z][a-z0-9-]*$/.test(s));
}
