import assert from "node:assert/strict"
import { spawn } from "node:child_process"
import { readFile } from "node:fs/promises"
import { test } from "node:test"
import { fileURLToPath } from "node:url"
import { createMessageConnection, StreamMessageReader, StreamMessageWriter } from "vscode-jsonrpc/node"

async function editor(t, exercise) {
  const child = spawn(process.execPath, [fileURLToPath(new URL("server.mjs", import.meta.url))], {
    stdio: ["pipe", "pipe", "inherit"],
    env: { ...process.env, VOW_BIN: process.env.VOW_BIN || fileURLToPath(new URL("../target/vow", import.meta.url)) }
  })
  const client = createMessageConnection(new StreamMessageReader(child.stdout), new StreamMessageWriter(child.stdin))
  t.after(() => {
    client.dispose()
    child.kill()
  })
  client.listen()
  await client.sendRequest("initialize", { processId: process.pid, rootUri: null, capabilities: {} })
  await client.sendNotification("initialized", {})
  function next(version) {
    return new Promise(resolve => {
      const listener = client.onNotification("textDocument/publishDiagnostics", data => {
        if (data.version === version) {
          listener.dispose()
          resolve(data.diagnostics)
        }
      })
    })
  }
  await exercise(client, next)
  await client.sendRequest("shutdown")
  await client.sendNotification("exit")
}

function editorTest(name, exercise) {
  test(name, { timeout: 30000 }, t => editor(t, exercise))
}

editorTest("unsaved code uses the compiler and pinned libraries", async (client, next) => {
  const file = new URL("../examples/checkout/Sale.vow", import.meta.url)
  const uri = file.href
  const source = await readFile(file, "utf8")
  const first = next(1)
  await client.sendNotification("textDocument/didOpen", {
    textDocument: { uri, version: 1, languageId: "vow", text: source.replace("order: Order", "order: Unknown") }
  })
  const [problem] = await first
  assert.equal(problem.code, "V104", problem.message)
  assert.equal(problem.range.start.line, 4)
  assert.equal(problem.range.start.character, source.split("\n")[4].indexOf("Order"))
  assert.match(problem.message, /Unknown type 'Unknown'/)
  assert.doesNotMatch(problem.message, /\^+/)
  const multiple = next(2)
  await client.sendNotification("textDocument/didChange", {
    textDocument: { uri, version: 2 },
    contentChanges: [{ text: source.replaceAll("order: Order", "order: Unknown") }]
  })
  const errors = await multiple
  assert(errors.length > 1)
  assert(errors.every(item => item.code === "V104"))
  assert(errors.some(item => item.range.start.line > 4))
  const second = next(3)
  await client.sendNotification("textDocument/didChange", {
    textDocument: { uri, version: 3 },
    contentChanges: [{ text: source.replace("order: Order", "order:Order") }]
  })
  assert.deepEqual(await second, [])
  const textDocument = { uri }
  const position = { line: 4, character: 28 }
  const hover = await client.sendRequest("textDocument/hover", { textDocument, position })
  assert.match(hover.contents.value, /Order/)
  const choices = await client.sendRequest("textDocument/completion", { textDocument, position })
  assert(choices.some(item => item.label === "Desk.Submit"))
  const edits = await client.sendRequest("textDocument/formatting", { textDocument, options: { insertSpaces: true, tabSize: 2 } })
  assert(edits[0].newText.includes("Submit(order: Order)"))
  const incomplete = source.replace("start Desk.Submit", "start Desk.")
  await client.sendNotification("textDocument/didChange", {
    textDocument: { uri, version: 4 }, contentChanges: [{ text: incomplete }]
  })
  const partial = { textDocument, position: { line: 12, character: "  start Desk.".length } }
  const matches = await client.sendRequest("textDocument/completion", partial)
  assert.deepEqual(matches.map(item => item.label), ["Submit"])
  assert.match(matches[0].detail, /Previous declarations/)
  assert.equal(await client.sendRequest("textDocument/hover", partial), null)
  assert.equal(await readFile(file, "utf8"), source)
})

editorTest("flow diagnostics and qualified completions follow edited participants", async (client, next) => {
  const flow = new URL("../examples/checkout/shop.vow", import.meta.url)
  const wiring = await readFile(flow, "utf8")
  const linked = next(5)
  await client.sendNotification("textDocument/didOpen", {
    textDocument: { uri: flow.href, version: 5, languageId: "vow", text: wiring.replace("use Sale", "use Missing") }
  })
  assert.equal((await linked)[0].code, "V401")
  const restored = next(6)
  await client.sendNotification("textDocument/didChange", {
    textDocument: { uri: flow.href, version: 6 }, contentChanges: [{ text: wiring }]
  })
  assert.deepEqual(await restored, [])
  const linkedPosition = { line: wiring.split("\n").findIndex(line => line.includes("Sale.Desk.Submit")), character: 15 }
  const input = await client.sendRequest("textDocument/hover", { textDocument: { uri: flow.href }, position: linkedPosition })
  assert.match(input.contents.value, /Sale.Desk.Submit.*Order/)
  const line = linkedPosition.line
  const character = wiring.split("\n")[line].indexOf("Sale.Desk.Submit") + "Sale.Desk.".length
  const qualified = await client.sendRequest("textDocument/completion", {
    textDocument: { uri: flow.href }, position: { line, character }
  })
  assert.deepEqual(qualified.map(item => item.label), ["Submit"])
  assert.equal(await readFile(flow, "utf8"), wiring)

})

editorTest("policy declarations update hover, completion and missing answers", async (client, next) => {
  const policyFile = new URL("../modules/driver/src/test/resources/classify.vow", import.meta.url)
  const policy = await readFile(policyFile, "utf8")
  const typed = next(7)
  await client.sendNotification("textDocument/didOpen", {
    textDocument: { uri: policyFile.href, version: 7, languageId: "vow", text: policy }
  })
  assert.deepEqual(await typed, [])
  const lines = policy.split("\n")
  const call = lines.findIndex(row => row.includes("match classify("))
  const site = {
    textDocument: { uri: policyFile.href },
    position: { line: call, character: lines[call].indexOf("classify") }
  }
  const signature = await client.sendRequest("textDocument/hover", site)
  assert.equal(signature.contents.value, "policy classify(reply: Reply, origin: Source) -> Result")
  const labels = (await client.sendRequest("textDocument/completion", site)).map(item => item.label)
  for (const word of ["given", "fixed", "matching", "require", "match", "classify", "ticket"]) {
    assert(labels.includes(word), word)
  }
  const incompletePolicy = next(8)
  await client.sendNotification("textDocument/didChange", {
    textDocument: { uri: policyFile.href, version: 8 },
    contentChanges: [{ text: policy.replace("Decline | Refer", "Decline | Refer | Delay") }]
  })
  const [missing] = await incompletePolicy
  assert.equal(missing.code, "V141")
  assert.match(missing.message, /Delay/)
})
