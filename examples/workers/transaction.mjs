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
  if (snapshot !== undefined && (!(snapshot?.bytes instanceof Uint8Array) || snapshot.version == null)) {
    throw new TypeError("Expected bytes and version together, or undefined for a missing pool")
  }
  const version = snapshot?.version
  const input = snapshot && Buffer.from(snapshot.bytes)
  const directory = await mkdtemp(join(tmpdir(), "vow-worker-"))
  try {
    const path = join(directory, "input")
    const proposal = join(directory, "proposal")
    if (input) await writeFile(path, input)
    const { stdout } = await execute(compiler, [
      operation, flow, path, "--case", id, "--propose", proposal, ...args,
    ], { maxBuffer: 8 * 1024 * 1024 })
    if (!stdout.startsWith("PROPOSAL ")) return { status: "unchanged", output: stdout }

    const bytes = await readFile(proposal)
    const before = input ? digest(input) : "absent"
    const header = `PROPOSAL ${before} ${digest(bytes)}\n`
    if (!stdout.startsWith(header)) throw new Error("Snapshot mismatch")
    const committed = await store.compareAndSwap(version, bytes)
    if (committed === false) return { status: "conflict" }
    if (committed !== true) throw new Error("Unconfirmed write. Reload the authoritative pool")
    return { status: "committed", output: stdout.slice(header.length) }
  } finally {
    await rm(directory, { recursive: true, force: true })
  }
}
