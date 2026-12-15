import assert from "node:assert/strict"
import { createServer } from "node:http"
import { once } from "node:events"
import { buffer } from "node:stream/consumers"
import { test } from "node:test"
import { fileURLToPath } from "node:url"
import { checkStore } from "./contract.mjs"
import { httpStore } from "./http.mjs"
import { transact } from "./transaction.mjs"

const binary = process.env.VOW_BIN || fileURLToPath(new URL("../../target/vow", import.meta.url))
const flow = fileURLToPath(new URL("../studio/batch.vow", import.meta.url))

async function testStore(t) {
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
  return { store: httpStore(url), version: () => version }
}

test("a fresh pool supports conflicting writes and never reuses a version", async t => {
  const { store } = await testStore(t)
  await checkStore(store)
  await assert.rejects(checkStore(store), /disposable test key/)
})

test("independent workers must win the storage transaction before delivery", { timeout: 60000 }, async t => {
  const { store, version } = await testStore(t)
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
  assert.equal(version(), 4)
})

test("a strong ETag preserves opaque bytes when passed back to the store", async () => {
  const tag = '"\x80\xff"'
  const store = httpStore("pool", async (_, options) => {
    if (options.method === "GET") return new Response("snapshot", { headers: { ETag: tag } })
    assert.equal(options.headers["If-Match"], tag)
    return new Response(null, { status: 204 })
  })
  const snapshot = await store.read()
  assert.equal(snapshot.version, tag)
  assert.equal(await store.compareAndSwap(snapshot.version, Buffer.of(0)), true)
})

test("a missing or weak version cannot authorize a conditional write", async () => {
  for (const tag of [null, 'W/"weak"', "*", '"a", "b"', ""]) {
    const store = httpStore("pool", async () => new Response("snapshot", {
      headers: tag === null ? {} : { ETag: tag },
    }))
    await assert.rejects(store.read(), /strong ETag/)
    await assert.rejects(store.compareAndSwap(tag, Buffer.of(0)), /strong ETag/)
  }
})

test("only a confirmed conditional PUT publishes a result", async () => {
  for (const status of [200, 201, 202, 204, 307, 412, 503]) {
    const store = httpStore("pool", async (_, options) => {
      assert.equal(options.redirect, "error")
      assert.equal(options.cache, "no-store")
      assert.equal(options.headers["If-Match"], '"42"')
      return new Response(null, { status })
    })
    const write = store.compareAndSwap('"42"', Buffer.of(0))
    if ([200, 201, 204, 412].includes(status)) assert.equal(await write, status !== 412)
    else await assert.rejects(write, /Unconfirmed pool write/)
  }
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
