import { execFile } from "node:child_process"
import { createHash } from "node:crypto"
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { promisify } from "node:util"

const execute = promisify(execFile)
const digest = data => createHash("sha256").update(data).digest("hex")

export async function transact(store, compiler, flow, id, operation, args) {
  const snapshot = await store.read()
  const directory = await mkdtemp(join(tmpdir(), "vow-worker-"))
  try {
    const path = join(directory, "input")
    const proposal = join(directory, "proposal")
    if (snapshot) await writeFile(path, snapshot.bytes)
    const { stdout } = await execute(compiler, [
      operation, flow, path, "--case", id, "--propose", proposal, ...args,
    ])
    if (!stdout.startsWith("PROPOSAL ")) return { status: "unchanged", output: stdout }

    const bytes = await readFile(proposal)
    const before = snapshot ? digest(snapshot.bytes) : "absent"
    const header = `PROPOSAL ${before} ${digest(bytes)}\n`
    if (!stdout.startsWith(header)) throw new Error("Snapshot mismatch")
    const committed = await store.compareAndSwap(snapshot?.version, bytes)
    if (!committed) return { status: "conflict" }
    return { status: "committed", output: stdout.slice(header.length) }
  } finally {
    await rm(directory, { recursive: true, force: true })
  }
}
