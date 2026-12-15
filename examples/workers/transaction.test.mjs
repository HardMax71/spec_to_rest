import assert from "node:assert/strict"
import { createServer } from "node:http"
import { once } from "node:events"
import { buffer } from "node:stream/consumers"
import { test } from "node:test"
import { fileURLToPath } from "node:url"
import { transact } from "./transaction.mjs"

const binary = process.env.VOW_BIN || fileURLToPath(new URL("../../target/vow", import.meta.url))
const flow = fileURLToPath(new URL("../studio/batch.flow", import.meta.url))

test("independent workers must win the storage transaction before delivery", { timeout: 60000 }, async t => {
  let snapshot
  let version = 0
  const server = createServer(async (req, res) => {
    if (req.method === "GET") {
      res.writeHead(snapshot ? 200 : 404, { ETag: `"${version}"` }).end(snapshot)
      return
    }
    const bytes = await buffer(req)
    const ok = snapshot ? req.headers["if-match"] === `"${version}"` : req.headers["if-none-match"] === "*"
    if (ok) {
      snapshot = bytes
      version++
    }
    res.writeHead(ok ? 204 : 412).end()
  })
  server.listen(0, "127.0.0.1")
  await once(server, "listening")
  t.after(() => {
    server.closeAllConnections()
    server.close()
  })
  const url = `http://127.0.0.1:${server.address().port}/pool`
  const store = {
    async read() {
      const response = await fetch(url)
      if (response.status === 404) return undefined
      assert.equal(response.status, 200)
      return { bytes: Buffer.from(await response.arrayBuffer()), version: response.headers.get("etag") }
    },
    async compareAndSwap(tag, body) {
      const headers = tag ? { "If-Match": tag } : { "If-None-Match": "*" }
      const result = await fetch(url, { method: "PUT", headers, body })
      assert([204, 412].includes(result.status))
      return result.status === 204
    }
  }
  for (const id of ["A", "B"]) {
    const opened = await transact(store, binary, flow, id, "post", ["--id", "open", "--at", "0", "Slot.Desk.Open"])
    assert.equal(opened.status, "committed")
  }

  async function race(ids, operation, args) {
    const fixed = await store.read()
    const worker = { ...store, read: async () => fixed }
    const attempts = await Promise.all(ids.map(id => transact(worker, binary, flow, id, operation, args)))
    assert.equal(attempts.filter(a => a.status === "committed").length, 1)
    assert.deepEqual(attempts.find(a => a.status === "conflict"), { status: "conflict" })
    return attempts.findIndex(a => a.status === "committed")
  }

  const reserve = ["--id", "reserve", "--at", "1", "Slot.Desk.Choose(first=Cover)"]
  const ids = ["A", "B"]
  const winner = await race(ids, "post", reserve)
  const key = ids[winner]
  await assert.rejects(transact(store, binary, flow, ids[1 - winner], "post", reserve), /V411/)
  const duplicate = await transact(store, binary, flow, key, "post", reserve)
  assert.equal(duplicate.status, "unchanged")
  assert.match(duplicate.output, /DUPLICATE reserve/)
  await race([key, key], "claim", ["reserve.1", "--for", "60000"])
  assert.equal(version, 4)
})

const open = ["--id", "open", "--at", "0", "Slot.Desk.Open"]

test("only an explicit commit authorizes the worker to use tentative output", async () => {
  for (const result of [undefined, "conflict", { ok: false }]) {
    const store = { read: async () => undefined, compareAndSwap: async () => result }
    await assert.rejects(transact(store, binary, flow, "A", "post", open), /Unconfirmed write/)
  }
  for (const snapshot of [null, { bytes: Buffer.of(0) }, { version: 1 }]) {
    const store = { read: async () => snapshot }
    await assert.rejects(transact(store, binary, flow, "A", "post", open), /bytes and version/)
  }
})

test("replay after losing a commit response cannot issue the same post twice", async () => {
  let snapshot
  let writes = 0
  const store = {
    read: async () => snapshot,
    async compareAndSwap(expected, bytes) {
      assert.equal(expected, undefined)
      snapshot = { version: ++writes, bytes }
      throw new Error("Connection lost after commit")
    }
  }
  await assert.rejects(transact(store, binary, flow, "A", "post", open), /Connection lost/)
  const retry = await transact(store, binary, flow, "A", "post", open)
  assert.equal(retry.status, "unchanged")
  assert.match(retry.output, /DUPLICATE open/)
  assert.equal(writes, 1)
})
