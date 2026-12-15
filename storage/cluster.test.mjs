import assert from "node:assert/strict"
import { execFileSync, spawn } from "node:child_process"
import { once } from "node:events"
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises"
import { createServer } from "node:net"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { test } from "node:test"
import { setTimeout as wait } from "node:timers/promises"
import { fileURLToPath } from "node:url"
import { transact } from "../examples/workers/transaction.mjs"
import { poolStore } from "./client.mjs"

const local = path => fileURLToPath(new URL(path, import.meta.url))
const server = process.env.VOW_STORE || local("../target/vow-store")
const compiler = process.env.VOW_BIN || local("../target/vow")
const batch = local("../examples/studio/batch.flow")

async function credentials(folder, name, ca) {
  const file = suffix => join(folder, name + suffix)
  const args = ["req", "-new", "-nodes", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1",
    "-x509", "-days", "1", "-subj", "/CN=" + name, "-out", file(".crt"), "-keyout", file(".key")]
  if (ca) args.push("-CA", join(folder, ca + ".crt"), "-CAkey", join(folder, ca + ".key"),
    "-addext", "subjectAltName=IP:127.0.0.1", "-addext", "basicConstraints=critical,CA:FALSE")
  else args.push("-addext", "basicConstraints=critical,CA:TRUE")
  execFileSync("openssl", args, { stdio: "pipe" })
  return { cert: await readFile(file(".crt")), key: await readFile(file(".key")) }
}

async function addresses() {
  const held = []
  try {
    for (let i = 0; i < 6; i++) {
      const socket = createServer().listen(0, "127.0.0.1")
      held.push(socket)
      await once(socket, "listening")
    }
    return held.map(socket => "127.0.0.1:" + socket.address().port)
  } finally {
    for (const socket of held) socket.close()
  }
}

test("replicated pool survives a leader crash and refuses to serve an isolated replica",
  { timeout: 90000 }, async t => {
    const dir = await mkdtemp(join(tmpdir(), "vow-store-"))
    const nodes = new Map()
    const logs = []
    async function stop(id) {
      const child = nodes.get(id)
      if (child.exitCode === null && child.signalCode === null) {
        const exit = once(child, "exit")
        child.kill("SIGKILL")
        await exit
      }
      nodes.delete(id)
    }
    t.after(async () => {
      await Promise.all([...nodes.keys()].map(stop))
      await rm(dir, { recursive: true, force: true })
    })
    const ca = (await credentials(dir, "cluster")).cert
    const workers = await credentials(dir, "workers")
    const rotation = await credentials(dir, "rotation")
    const member = await credentials(dir, "node", "cluster")
    const worker = await credentials(dir, "worker", "workers")
    const ports = await addresses()
    const peers = ports.slice(0, 3)
    const urls = ports.slice(3).map(p => "https://" + p)
    function settings(id, workerCA = "rotation-bundle.crt") {
      return [
        "-peer", peers[id], "-members", peers.join(","), "-listen", ports[id+3],
        "-cert", "node.crt", "-key", "node.key", "-peer-ca", "cluster.crt", "-worker-ca", workerCA,
        "-data", "data" + id,
      ]
    }
    await writeFile(join(dir, "rotation-bundle.crt"), Buffer.concat([rotation.cert, workers.cert]))
    await writeFile(join(dir, "mixed.crt"), Buffer.concat([workers.cert, ca]))
    for (const [roots, message] of [
      ["cluster.crt", /separate trust roots/],
      ["mixed.crt", /separate trust roots/],
      ["worker.crt", /invalid CA certificate/],
      ["worker.key", /expected PEM certificates/],
    ]) {
      assert.throws(() => execFileSync(server, settings(0, roots), { cwd: dir, stdio: "pipe" }),
        message)
    }
    function start(id, fresh = false) {
      const child = spawn(server, [...settings(id), ...(fresh ? ["-init"] : [])],
        { cwd: dir, stdio: ["ignore", "ignore", "pipe"] })
      child.stderr.on("data", chunk => logs.push(chunk.toString()))
      nodes.set(id, child)
    }
    const store = poolStore(urls, { ...worker, ca }, 3000)
    async function leader() {
      for (let round = 0; round < 80; round++) {
        for (const id of nodes.keys()) {
          try {
            await poolStore([urls[id]], { ...worker, ca }, 1500).read()
            return id
          } catch {}
        }
        await wait(150)
      }
      assert.fail(logs.slice(-12).join(""))
    }

    for (const i of [0, 1, 2]) start(i, true)
    const first = await leader()
    await assert.rejects(poolStore(urls, { ...member, ca }).read())
    assert.equal(await store.read(), undefined)
    const post = (s, id, args) => transact(s, compiler, batch, id, "post", args)
    const open = ["--id", "open", "--at", "0", "Slot.Desk.Open"]
    for (const id of ["A","B"]) assert.equal((await post(store, id, open)).status, "committed")
    const old = await store.read()
    await stop(first)
    const second = await leader()
    assert.deepEqual(await store.read(), old)
    const fixed = { ...store, read: async () => old }
    const reserve = ["--id", "reserve", "--at", "1", "Slot.Desk.Choose(first=Cover)"]
    const attempts = await Promise.all(["A","B"].map(id => post(fixed, id, reserve)))
    assert.deepEqual(attempts.map(x => x.status).sort(), ["committed", "conflict"])
    assert.equal(await store.compareAndSwap(old.version, old.bytes), false)
    const state = await store.read()
    await stop([...nodes.keys()].find(id => id !== second))
    await assert.rejects(store.read())
    await assert.rejects(post({ ...store, read: async () => state }, "C", open))
    start(first)
    await leader()
    assert.ok(["committed", "unchanged"].includes((await post(store, "C", open)).status))
    assert.equal((await post(store, "C", open)).status, "unchanged")
    const winner = attempts[0].status === "committed" ? "A" : "B"
    const claim = await transact(store, compiler, batch, winner, "claim", ["reserve.1", "--for", "60000"])
    assert.equal(claim.status, "committed")
    const before = await store.read()
    await Promise.all([...nodes.keys()].map(stop))
    for (const i of [0,1,2]) start(i)
    await leader()
    assert.deepEqual(await store.read(), before)
    assert.equal(await store.compareAndSwap(old.version, old.bytes), false)
    await Promise.all([...nodes.values()].map(async child => {
      const exit = once(child, "exit", { signal: AbortSignal.timeout(20000) })
      assert.ok(child.kill("SIGTERM"))
      assert.deepEqual(await exit, [0, null])
    }))
  })
