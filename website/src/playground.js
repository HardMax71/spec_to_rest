import { EditorView } from "@codemirror/view"
import { scalaState, showDiagnostic, sourceState } from "./editor"

const find = selector => document.querySelector(selector)
const examples = JSON.parse(find("#examples").textContent)
const selection = find("#example")
const report = find("#result")
const tabs = find("wa-tab-group")
const files = find("#file")
const check = find("#check")
const build = find("#build")
const jump = find("#jump")
// The panes use shadow slots, but both editors live in the document.
const editor = new EditorView({ parent: find("#editor"), root: document })
const scala = new EditorView({ parent: find("#scala"), root: document })
const drafts = examples.map(item => item.source)
let generated = {}
let online = false
let running = false
let revision = 0

const narrow = matchMedia("(max-width: 48em)")
function resize() { find("wa-split-panel").orientation = narrow.matches ? "vertical" : "horizontal" }
resize()
narrow.addEventListener("change", resize)
if (/Mac|iPhone|iPad/.test(navigator.platform)) find("#check small").textContent = "Cmd + Enter"

function status(text, variant = "neutral") {
  find("#status").variant = variant
  find("#status").textContent = text
}

function showFile(name) {
  const code = generated[name]
  if (typeof code !== "string") return
  scala.setState(scalaState(code))
  find("#copy-scala").value = code
}

function showResults(output, artifacts = {}) {
  report.textContent = output
  generated = artifacts
  const names = Object.keys(artifacts)
  const hasFiles = names.length > 0
  find("wa-tab[panel=files]").disabled = !hasFiles
  tabs.active = hasFiles ? "files" : "messages"
  files.replaceChildren(...names.map(name => {
    const option = document.createElement("wa-option")
    option.textContent = name
    option.value = name
    return option
  }))
  if (hasFiles) {
    files.value = names[0]
    showFile(names[0])
  }
  showDiagnostic(editor, output, jump)
}

function changed(source) {
  revision++
  const item = examples[selection.value]
  drafts[selection.value] = source
  find("#copy-source").value = source
  find("#filename").textContent = item.name + (source === item.source ? "" : " *")
  if (!online) {
    status("Edit only")
    showResults("Live checks are unavailable here. Download the file to check it on your computer.\n\nvow check " + item.name + "\nvow build " + item.name)
  } else {
    status("Ready")
    showResults(source === item.source ? "Choose Check to test this example." : "Your changes haven't been checked yet.")
  }
}

function openExample(reset = false) {
  const index = selection.value
  const source = reset ? examples[index].source : drafts[index]
  editor.setState(sourceState(source, text => queueMicrotask(() => changed(text)), () => run("check")))
  changed(source)
}

async function run(action) {
  if (running || !online) return
  const button = action === "check" ? check : build
  const submitted = revision
  const { name } = examples[selection.value]
  const source = editor.state.doc.toString()
  running = check.disabled = build.disabled = button.loading = true
  status(action === "check" ? "Checking" : "Building", "brand")
  showResults("vow " + action + " " + name)
  const start = performance.now()
  try {
    const response = await fetch("/api/compile", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ action, source, name }),
      signal: AbortSignal.timeout(25000),
    })
    const { output, files } = await response.json()
    if (submitted !== revision) return
    const elapsed = ((performance.now() - start) / 1000).toFixed(2)
    const limited = output.startsWith("LIMITED")
    const incomplete = output.startsWith("INCONCLUSIVE") && !output.includes("\nERROR ")
    const outcome = action === "build" ? "Built" : "Passed"
    if (limited || incomplete) status(limited ? "Limited" : "Inconclusive", "warning")
    else status((response.ok ? outcome : "Failed") + " in " + elapsed + "s", response.ok ? "success" : "danger")
    showResults(output, files)
  } catch {
    if (submitted !== revision) return
    status("Unavailable", "danger")
    showResults("Could not reach the compiler. Retry or download the file to check it locally.")
  } finally {
    running = check.disabled = build.disabled = button.loading = false
  }
}

function download(name, text) {
  const link = document.createElement("a")
  link.href = URL.createObjectURL(new Blob([text], { type: "text/plain;charset=utf-8" }))
  link.download = name
  link.click()
  setTimeout(() => URL.revokeObjectURL(link.href), 1000)
}

check.onclick = () => run("check")
build.onclick = () => run("build")
find("#reset").onclick = () => openExample(true)
find("#save-source").onclick = () => download(examples[selection.value].name, editor.state.doc.toString())
find("#save-scala").onclick = () => download(files.value, generated[files.value])
selection.addEventListener("change", () => openExample())
files.addEventListener("change", () => showFile(files.value))

async function start() {
  await selection.updateComplete
  if (new URLSearchParams(location.search).get("bug") === "refunds") {
    drafts[0] = drafts[0].replace("amount < limit", "amount <= limit")
  }
  openExample()
  const initial = revision
  online = !location.hostname.endsWith(".github.io") &&
    await fetch("/api/health", { signal: AbortSignal.timeout(5000) })
      .then(response => response.ok && response.headers.get("content-type")?.includes("application/json"))
      .catch(() => false)
  if (!online) {
    find("#notice").textContent = "This preview supports editing and downloading files."
  } else {
    check.disabled = build.disabled = false
    if (revision === initial) run("check")
    else changed(editor.state.doc.toString())
  }
}
start()
