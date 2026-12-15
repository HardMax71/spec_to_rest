import assert from "node:assert/strict"

export async function checkStore(store) {
  assert.equal(await store.read(), undefined, "Use a fresh, disposable test key")
  const data = [Buffer.of(0, 255), Buffer.of(254, 0)]
  async function race(version) {
    const results = await Promise.all(data.map(bytes => store.compareAndSwap(version, bytes)))
    assert.equal(results.filter(x => x === true).length, 1, "Expected one confirmed write")
    assert.equal(results.filter(x => x === false).length, 1, "Expected one conflict")
    const current = await store.read()
    assert.ok(current?.version != null, "Expected bytes and a version together")
    assert.deepEqual(Buffer.from(current.bytes), data[results.indexOf(true)])
    return current
  }

  const first = await race(undefined)
  const second = await race(first.version)
  assert.equal(await store.compareAndSwap(second.version, first.bytes), true)
  assert.equal(await store.compareAndSwap(first.version, data[1]), false, "Old versions must stay invalid")
  assert.equal(await store.compareAndSwap(undefined, data[0]), false, "Create cannot overwrite")
  assert.deepEqual(Buffer.from((await store.read()).bytes), Buffer.from(first.bytes))
}
