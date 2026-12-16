#!/usr/bin/env node
import { execFile } from "node:child_process"
import { fileURLToPath } from "node:url"
import { createConnection, TextDocuments, TextDocumentSyncKind, DiagnosticSeverity } from "vscode-languageserver/node"
import { TextDocument } from "vscode-languageserver-textdocument"

const documents = new TextDocuments(TextDocument)
const server = createConnection(process.stdin, process.stdout)
const compiler = process.env.VOW_BIN || "vow"
const pending = new Map()
const symbols = new WeakMap()
const keywords = `edition module version key type instant import source sink process state start in on when and
  fixed policy match given matching require
  otherwise reject emit expect commitment issue keep pending settle deadline inclusive exclusive check at
  overdue receipt timely late partial remaining from into cancel compensate journal history amend correct
  reverse to by as if then else decimal optional sequence flow use finish link avoid capacity offer accept cases`.split(/\s+/)

function run(command, doc, signal) {
  const path = fileURLToPath(doc.uri)
  const text = doc.getText()
  return new Promise(resolve => {
    const child = execFile(compiler, [command, path, "--stdin"],
      { signal, timeout: 15000, maxBuffer: 8 * 1024 * 1024 },
      (error, stdout, stderr) => resolve({ stdout, error: error && (stderr || error.message) }))
    child.stdin.on("error", err => {
      if (err.code !== "EPIPE") resolve({ error: err.message })
    })
    child.stdin.end(text, "utf8")
  })
}

function diagnostic(code, message, line = 0, character = 0) {
  return {
    source: "vow", code, message, severity: DiagnosticSeverity.Error,
    range: { start: { line, character }, end: { line, character: character + 1 } }
  }
}

function diagnostics(doc, error) {
  if (!error) return []
  const path = fileURLToPath(doc.uri)
  const blocks = error.trim().split(/\n\n(?=(?:ERROR|INCONCLUSIVE) V\d+  )/)
  const reports = blocks.flatMap(block => {
    const hit = /^(?:ERROR|INCONCLUSIVE) (V\d+)  ([^\n]+)\n  --> (.+):(\d+):(\d+)\n?/.exec(block)
    if (!hit) return []
    const [, code, message, file, line, column] = hit
    if (file !== path) return [diagnostic(code, block)]
    const detail = block.slice(hit[0].length).trimStart().replace(/^\d+ \|[^\n]*\n +\| *\^+\n*/, "")
    return [diagnostic(code, [message, detail].filter(Boolean).join("\n"), +line - 1, +column - 1)]
  })
  if (reports.length) return reports
  return error.trim().split(/\n\n(?=.+:\d+:\d+: V\d+ )/).map(block => {
    const hit = /^(.+):(\d+):(\d+): (V\d+) ([^\n]+)/.exec(block)
    if (!hit || hit[1] !== path) return diagnostic(hit?.[4] || "vow", block)
    const hint = block.split("\n").slice(3).join("\n")
    return diagnostic(hit[4], [hit[5], hint].filter(Boolean).join("\n"), +hit[2] - 1, +hit[3] - 1)
  })
}

function cancel(uri) {
  const previous = pending.get(uri)
  if (previous) {
    clearTimeout(previous.timer)
    previous.abort.abort()
    pending.delete(uri)
  }
}

function validate({ document: doc }) {
  const { uri, version } = doc
  cancel(uri)
  if (!uri.startsWith("file:")) return
  const abort = new AbortController()
  const timer = setTimeout(async () => {
    const result = await run("check", doc, abort.signal)
    if (abort.signal.aborted || documents.get(uri)?.version !== version) return
    pending.delete(uri)
    if (!result.error) void declarations(doc)
    server.sendDiagnostics({ uri, version, diagnostics: diagnostics(doc, result.error) })
  }, 180)
  pending.set(uri, { timer, abort })
}

documents.onDidChangeContent(validate)
documents.onDidClose(({ document: { uri } }) => {
  cancel(uri)
  server.sendDiagnostics({ uri, diagnostics: [] })
})
documents.onDidSave(({ document }) => {
  if (document.uri.endsWith(".vow")) {
    for (const opened of documents.all()) {
      if (!opened.uri.endsWith(".vow")) continue
      symbols.delete(opened)
      validate({ document: opened })
    }
  }
})
server.onInitialize(() => ({
  capabilities: {
    textDocumentSync: { openClose: true, change: TextDocumentSyncKind.Incremental, save: true },
    documentFormattingProvider: true,
    hoverProvider: true,
    completionProvider: { triggerCharacters: ["."] }
  }
}))

async function inspect(doc) {
  const result = await run("inspect", doc)
  if (result.error) return undefined
  return result.stdout.split("\n").flatMap(detail => {
    const hit = /^(?:type|key|instant|state|source|sink|commitment|policy|fixed) ([\w.]+)/.exec(detail)
    const alias = /^  (\w+) = ([\w.]+)$/.exec(detail)
    if (alias) return [{ label: alias[1], detail: detail.trim() }]
    return hit ? [{ label: hit[1], detail }] : []
  })
}

async function declarations(doc, allowPrevious = false) {
  if (!doc?.uri.startsWith("file:") || !doc.uri.endsWith(".vow")) return []
  const cached = symbols.get(doc)
  const { version } = doc
  // Background validation, hover and completion can ask for the same version concurrently.
  const current = cached?.version === version ? cached : {
    version, inspection: inspect(doc), words: cached?.words
  }
  symbols.set(doc, current)
  const words = await current.inspection
  if (doc.version !== version || symbols.get(doc) !== current) return []
  if (!words) {
    if (!allowPrevious || !current.words) return []
    return current.words.map(w => ({ ...w, detail: "Previous declarations | " + w.detail }))
  }
  current.words = words
  return words
}

server.onCompletion(async ({ textDocument, position }) => {
  const doc = documents.get(textDocument.uri)
  if (!doc) return []
  const prefix = doc.getText().slice(0, doc.offsetAt(position)).match(/((?:\w+\.)+)\w*$/)?.[1]
  const words = await declarations(doc, true)
  if (prefix) return words.filter(w => w.label.startsWith(prefix)).map(w => ({ ...w, label: w.label.slice(prefix.length) }))
  return [...words, ...keywords.map(label => ({ label }))]
})
server.onHover(async ({ textDocument, position }) => {
  const doc = documents.get(textDocument.uri)
  if (!doc) return null
  const offset = doc.offsetAt(position)
  const word = [...doc.getText().matchAll(/[A-Za-z][A-Za-z0-9.]*/g)].find(hit => hit.index <= offset && offset < hit.index + hit[0].length)
  if (!word) return null
  const found = (await declarations(doc)).find(w => w.label === word[0])
  return found ? { contents: { kind: "plaintext", value: found.detail } } : null
})
server.onDocumentFormatting(async ({ textDocument }) => {
  const doc = documents.get(textDocument.uri)
  if (!doc?.uri.startsWith("file:")) return []
  const version = doc.version
  const result = await run("fmt", doc)
  if (result.error || doc.version !== version || result.stdout === doc.getText()) return []
  return [{
    range: { start: doc.positionAt(0), end: doc.positionAt(doc.getText().length) },
    newText: result.stdout
  }]
})
server.onShutdown(() => {
  for (const uri of pending.keys()) cancel(uri)
})
documents.listen(server)
server.listen()
