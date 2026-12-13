"use client";

import { useEffect, useMemo, useRef, useState } from "react";
import { Group, Panel, Separator } from "react-resizable-panels";
import { buttonVariants } from "fumadocs-ui/components/ui/button";
import type { EditorView } from "@codemirror/view";
import { ArrowRight, BookOpen, Download, FileUp, LoaderCircle, Play, RotateCcw } from "lucide-react";
import { PLAYGROUND_EXAMPLES as examples } from "@/lib/playground-examples.generated";
import type { Targets } from "@/lib/targets";
import { SpecEditor, goToLine } from "./playground/editor";
import { CopyText, Results, download, parseResult, type Issue } from "./playground/results";
import "./playground/style.css";

const modes = {
  check: ["Check", "Parse the spec and check declarations and references before you run the solver."],
  verify: ["Verify", "Look for a state where an operation breaks an invariant. Expand any check to see its scope."],
  compile: ["Generate", "Build a project, inspect its routes and download the files. Review generated stubs before running the service."],
  summary: ["Summary", "See how the compiler classifies each operation."],
  ir: ["IR", "Inspect the compiler's internal representation of the service."],
  dafny: ["Dafny", "Inspect the state and method contracts translated into Dafny."],
  synth: ["Synthesize", "Send one operation to a model for implementation and verification. Provider charges may apply."],
} as const;
type Mode = keyof typeof modes;
const primary: Mode[] = ["check", "verify", "compile"];
const secondary: Mode[] = ["summary", "ir", "dafny", "synth"];
const names: Record<string, string> = {
  fastapi: "FastAPI · Python", chi: "chi · Go", express: "Express · TypeScript",
  postgres: "PostgreSQL", sqlite: "SQLite", mysql: "MySQL",
};
const models = ["gpt-5-mini", "gpt-5", "gpt-4.1", "claude-sonnet-4-6", "claude-haiku-4-5"];
const icon = buttonVariants({ variant: "ghost", size: "icon-xs" });
const primaryButton = buttonVariants({ variant: "primary", className: "pg-run" });
const empty: Issue[] = [];
const initialTargets = { frameworks: ["fastapi", "chi", "express"], dbs: ["sqlite", "postgres", "mysql"], synthesis: false };
const intro = [
  ["library-loans", "Build the loans API", "compile"],
  ["broken_decrement", "Find a counterexample", "verify"],
  ["library", "Explore reservations", "check"],
] as const;
const first = examples.find(e => e.name === "library-loans")!;
const storageKey = (name: string) => "vowfox:draft:" + name;
type Run = {
  mode: Mode;
  input: string;
  ms: number;
  result: ReturnType<typeof parseResult>;
};

export function Playground() {
  const [name, setName] = useState(first.name);
  const [spec, setSpec] = useState(first.spec);
  const [mode, setMode] = useState<Mode>("check");
  const [targets, setTargets] = useState(initialTargets);
  const [framework, setFramework] = useState("fastapi");
  const [db, setDb] = useState("sqlite");
  const [model, setModel] = useState(models[0]);
  const [op, setOp] = useState("");
  const [key, setKey] = useState("");
  const [run, setRun] = useState<Run>();
  const [busy, setBusy] = useState(false);
  const [results, setResults] = useState(false);
  const [error, setError] = useState("");
  const [loaded, setLoaded] = useState(false);
  const [saved, setSaved] = useState(false);
  const editor = useRef<EditorView | null>(null);
  const file = useRef<HTMLInputElement>(null);
  const pending = useRef<AbortController | null>(null);
  const original = examples.find(e => e.name === name)?.spec ?? "";
  const operations = useMemo(() => Array.from(spec.replace(/\/\/.*/g, "").matchAll(/\boperation\s+(\w+)/g), m => m[1]), [spec]);
  const operation = operations.includes(op) ? op : operations[0] ?? "";
  const synth = mode === "synth";
  useEffect(() => { if (!synth) setKey(""); }, [synth]);
  const compile = mode === "compile";
  const input = JSON.stringify({ target: mode, spec, report: mode === "verify",
    compile: compile ? { framework, db } : undefined,
    synth: synth ? { operation, model } : undefined });
  const size = new TextEncoder().encode(spec).length;
  const disabled = !spec.trim() || size > 51200 || (synth && (!targets.synthesis || !operation || !key.trim()));
  const current = run?.mode === mode ? run : undefined;
  const stale = current && current.input !== input;
  const data = current?.result;

  function selectExample(next: string, action?: Mode) {
    const source = examples.find(e => e.name === next)?.spec ?? "";
    setName(next);
    let text = source;
    try { text = sessionStorage.getItem(storageKey(next)) ?? source; } catch { /* Storage is optional. */ }
    setSpec(text);
    setRun(undefined);
    setError("");
    setResults(false);
    if (action) setMode(action);
  }

  useEffect(() => {
    const q = new URLSearchParams(location.search);
    const example = q.get("example");
    const action = q.get("mode") as Mode;
    const valid = example && examples.some(e => e.name === example);
    selectExample(valid ? example : first.name, Object.hasOwn(modes, action) ? action : "check");
    setLoaded(true);
    const abort = new AbortController();
    fetch("/api/meta", { signal: abort.signal }).then(r => r.json()).then((t: Targets & { synthesis: boolean }) => {
      if (!t.frameworks?.length || !t.dbs?.length) return;
      setTargets(t);
      const fw = q.get("framework") || "fastapi";
      const database = q.get("db") || "sqlite";
      setFramework(t.frameworks.includes(fw) ? fw : t.frameworks[0]);
      setDb(t.dbs.includes(database) ? database : t.dbs[0]);
    }).catch(() => {});
    return () => { abort.abort(); pending.current?.abort(); };
  }, []);

  useEffect(() => {
    if (!loaded) return;
    try {
      if (spec === original) sessionStorage.removeItem(storageKey(name));
      else sessionStorage.setItem(storageKey(name), spec);
      setSaved(true);
    } catch { setSaved(false); }
  }, [name, spec, original, loaded]);

  async function execute() {
    if (disabled || pending.current) return;
    const controller = new AbortController();
    pending.current = controller;
    setBusy(true);
    setResults(true);
    setRun(undefined);
    setError("");
    const start = performance.now();
    const headers = new Headers({ "content-type": "application/json" });
    if (synth) { headers.set("x-llm-api-key", key.trim()); setKey(""); }
    try {
      const response = await fetch("/api/compile", { method: "POST", headers, body: input, signal: controller.signal });
      const result = parseResult(await response.json(), mode);
      setRun({ mode, input, result, ms: Math.round(performance.now() - start) });
    } catch {
      setError(controller.signal.aborted ? "Stopped waiting. The server may finish this run." : "Couldn't read the compiler response. Try again or use the CLI.");
    } finally { pending.current = null; setBusy(false); }
  }

  function jump(line: number) {
    setResults(false);
    requestAnimationFrame(() => { if (editor.current) goToLine(editor.current, line); });
  }


  return <section className="pg not-prose" onKeyDown={event => {
    if ((event.ctrlKey || event.metaKey) && event.key === "Enter" && !synth) {
      event.preventDefault();
      void execute();
    }
  }}>
    <div className="pg-row pg-heading">
      <h1>Playground</h1>
      <a href="/spec-language"><BookOpen /> Language reference</a>
    </div>
    <div className="pg-studio">
      <div className="pg-bar">
        <fieldset disabled={busy} aria-label="Action">
          {primary.map(m => <button key={m} aria-pressed={mode === m} onClick={() => setMode(m)}>{modes[m][0]}</button>)}
          <select aria-label="More actions" className={secondary.includes(mode) ? "pg-active" : ""}
            value={secondary.includes(mode) ? mode : ""} onChange={e => setMode(e.target.value as Mode)}>
            <option value="" disabled>More</option>
            {secondary.map(m => <option key={m} value={m}>{modes[m][0]}</option>)}
          </select>
        </fieldset>
        {busy ? <button className={primaryButton} onClick={() => pending.current?.abort()}>Stop waiting</button>
          : <button className={primaryButton} disabled={disabled} onClick={execute}>
            <Play fill="currentColor" /> {synth ? "Send to provider" : "Run"} {!synth && <kbd>Ctrl ↵</kbd>}
          </button>}
      </div>
      {(compile || synth) && <fieldset className="pg-options" disabled={busy}>
        {compile ? <>
          <label>Framework <select value={framework} onChange={e => setFramework(e.target.value)}>
            {targets.frameworks.map(f => <option key={f} value={f}>{names[f] ?? f}</option>)}</select></label>
          <label>Database <select value={db} onChange={e => setDb(e.target.value)}>
            {targets.dbs.map(d => <option key={d} value={d}>{names[d] ?? d}</option>)}</select></label>
        </> : !targets.synthesis ? <small>
          Synthesis needs Dafny on the server. <a href="/synth/examples">Verify a body locally without a key</a>
        </small> : <>
          <select aria-label="Operation" value={operation} onChange={e => setOp(e.target.value)}>
            {operations.length ? operations.map((o, i) => <option key={i}>{o}</option>) : <option>Add an operation</option>}</select>
          <select aria-label="Model" value={model} onChange={e => setModel(e.target.value)}>
            {models.map(m => <option key={m}>{m}</option>)}</select>
          <input aria-label="API key" type="password" autoComplete="off" placeholder="Provider API key" value={key} onChange={e => setKey(e.target.value)} />
          <small>The docs server receives your key for this run and sends a prompt to the provider. Charges may apply. Four attempts at most. The $0.50 estimate can be exceeded.</small>
        </>}
      </fieldset>}
      <div className="pg-mobile">
        <button aria-pressed={!results} onClick={() => setResults(false)}>Source</button>
        <button aria-pressed={results} onClick={() => setResults(true)}>Results</button>
      </div>
      <Group className="pg-panes" data-results={results}>
        <Panel minSize="32%" className="flex flex-col">
          <div className="pg-header">
            <select aria-label="Example" value={name} disabled={busy} onChange={e => selectExample(e.target.value)}>
              <option value="custom">custom.spec</option>
              {examples.map(e => <option key={e.name} value={e.name}>{e.name}.spec</option>)}
            </select>
            <input ref={file} hidden type="file" accept=".spec,.txt" onChange={async event => {
              const f = event.target.files?.[0];
              event.target.value = "";
              if (!f) return;
              if (f.size > 51200) { setError("Choose a spec under 50 KiB."); return; }
              try {
                const text = await f.text();
                if (sessionStorage.getItem(storageKey("custom")) && !confirm("Replace your custom draft?")) return;
                selectExample("custom");
                setSpec(text);
              } catch { setError("Couldn't open this file."); }
            }} />
            <button className={icon} disabled={busy} title="Open a local spec" aria-label="Open a local spec" onClick={() => file.current?.click()}><FileUp /></button>
            <button className={icon} disabled={spec === original} title="Reset draft" aria-label="Reset draft" onClick={() => {
              if (confirm("Reset this draft? You can undo the reset in the editor.")) setSpec(original);
            }}><RotateCcw /></button>
            <CopyText value={spec} />
            <button className={icon} aria-label="Download spec" title="Download spec" onClick={() => download(name + ".spec", spec)}><Download /></button>
          </div>
          <SpecEditor key={name} editor={editor} value={spec} onEdit={setSpec}
            issues={!stale && data ? data.issues : empty} />
          <div className="pg-row pg-foot">
            <span>{spec.split("\n").length} lines · {(size / 1024).toFixed(1)} KiB</span>
            <span>{original === spec ? "Original" : saved ? "Draft saved in tab" : "Unsaved draft"}</span>
          </div>
        </Panel>
        <Separator aria-label="Resize editor" className="w-1.5 border-x bg-fd-secondary hover:bg-fd-muted-foreground/30" />
        <Panel minSize="32%" className="pg-results flex flex-col">
          <div role="status" className="pg-header">
            <strong>{modes[mode][0]}</strong>
            {busy ? <span><LoaderCircle className="animate-spin" /> Running</span>
              : current && <span className={stale || data?.issues.length && data.ok ? "pg-warning" : data?.ok ? "pg-ok" : "pg-error"}>
                {stale ? "Out of date" : data?.ok ? data.issues.length ? "Review" : "Complete" : "Failed"} · {current.ms} ms
              </span>}
          </div>
          <div className="pg-output" key={mode + String(busy)}>
            {busy ? <p>{modes[mode][1]}</p> : data ? <>
              {stale && <p>Source or options changed. Run again to refresh these results.</p>}
              <Results data={data} jump={stale ? undefined : jump} />
            </> : <>
              <h2>{name === "broken_decrement" ? "Can clicks go below zero?" : name === "library-loans" ? "Who has copy 7?" :
                name === "library" ? "Can Ann borrow a reserved copy?" : modes[mode][0] + " your spec"}</h2>
              <p>{modes[mode][1]}</p>
              {name === "library-loans" && <p>Run Verify. In <code>Borrow</code>, remove <code>reader in members</code>, then verify again. Can someone without a library card borrow a copy?</p>}
              {name === "library" && <p>Ben has a hold. Find the condition in <code>Borrow</code> that rules out lending his copy to Ann.</p>}
              <div className="pg-tours">
                <h3>Try an example</h3>
                {intro.map(([id, title, action]) => <button key={id} onClick={() => selectExample(id, action)}>
                  {title}<ArrowRight /></button>)}
              </div>
            </>}
            {name === "broken_decrement" && !busy && <details><summary>Hint for Decrement</summary>
              <p>Start at zero. Change <code>true</code> under <code>requires</code> to <code>clicks &gt; 0</code> and run Verify.</p>
            </details>}
            {data?.ok && mode === "check" && <button className="pg-link" onClick={() => setMode("verify")}>Try verification <ArrowRight /></button>}
          </div>
        </Panel>
      </Group>
    </div>
    {(error || size > 51200) && <p role="alert" className="pg-error">{error || "This draft exceeds the 50 KiB limit."}</p>}
    <div className="pg-row pg-note">
      <span>Run sends your spec to the docs server. Keep sensitive specs <a href="/install">local</a>.</span>
      <span>Ctrl or ⌘ + Enter to run</span>
    </div>
  </section>;
}
