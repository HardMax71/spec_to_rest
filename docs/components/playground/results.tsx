import { useState, type ReactNode } from "react";
import { Check, Copy, Download, FileCode2 } from "lucide-react";
import { strToU8, zipSync } from "fflate";

type FileEntry = { path: string; content: string; truncated: boolean };
type Span = { startLine: number };
type CheckResult = {
  id: string;
  status: string;
  trust: string;
  tool: string;
  detail?: string;
  sourceSpans?: Span[];
  diagnostic?: {
    message: string;
    primarySpan?: Span;
    suggestion?: string;
    narrative?: string;
    relatedSpans?: { span: Span; note: string }[];
  };
};
export type ResponseData = {
  ok: boolean;
  error?: string;
  stdout?: string;
  stderr?: string;
  files?: FileEntry[];
  totalFiles?: number;
};

export type Issue = { message: string; line: number; warning?: boolean };

export function parseResult(data: ResponseData, mode: string) {
  let checks: CheckResult[] = [];
  let incomplete = false;
  if (mode === "verify" && data.stdout) {
    try {
      const report = JSON.parse(data.stdout);
      if (Array.isArray(report.checks)) {
        checks = report.checks;
        incomplete = ["translation_limit", "trust_limit", "unknown"].includes(report.outcome);
      }
    } catch { /* Parse failures and interrupted runs have plain text diagnostics. */ }
  }
  const issues: Issue[] = checks.filter(c => c.status !== "sat").map(c => ({
    message: c.diagnostic?.message || c.detail || c.id,
    line: c.diagnostic?.primarySpan?.startLine ?? c.sourceSpans?.[0]?.startLine ?? 0,
    warning: c.status !== "unsat",
  }));
  const log = [data.stdout, data.stderr].filter(Boolean).join("\n").trim();
  if (!checks.length) {
    for (const match of log.matchAll(/playground\.spec:(\d+)(?::\d+)?:?\s*([^\n]*)/g)) {
      issues.push({ line: Number(match[1]), message: match[2], warning: data.ok });
    }
  }
  const label = incomplete ? "Incomplete" : !data.ok ? "Failed" : issues.length ? "Review" : "Complete";
  return { ...data, log, issues, checks, label };
}

export function download(name: string, value: Blob | string) {
  const link = document.createElement("a");
  link.href = URL.createObjectURL(typeof value === "string" ? new Blob([value], { type: "text/plain" }) : value);
  link.download = name;
  link.click();
  setTimeout(() => URL.revokeObjectURL(link.href), 5000);
}

export function CopyText({ value }: { value: string }) {
  const [label, setLabel] = useState("Copy");
  async function copy() {
    try { await navigator.clipboard.writeText(value); setLabel("Copied"); }
    catch { setLabel("Select and copy manually"); }
    setTimeout(() => setLabel("Copy"), 2000);
  }
  return <button type="button" aria-label={label} title={label} onClick={copy}>
    {label === "Copied" ? <Check /> : label === "Copy" ? <Copy /> : label}
  </button>;
}

function makeZip(files: FileEntry[]) {
  const entries = Object.fromEntries(files.map(({ path, content }) => [path, strToU8(content)]));
  return new Blob([new Uint8Array(zipSync(entries))], { type: "application/zip" });
}

function Files({ files, total }: { files: FileEntry[]; total?: number }) {
  const [filter, setFilter] = useState("");
  const [path, setPath] = useState(files.find(f => /openapi\.(yaml|json|yml)$/i.test(f.path))?.path ?? files[0].path);
  const hits = files.filter(f => f.path.toLowerCase().includes(filter.toLowerCase()));
  const file = hits.find(f => f.path === path) ?? hits[0];
  const partial = files.some(f => f.truncated) || files.length !== (total ?? files.length);
  return <>
    <div className="pg-row">
      <strong>{files.length} files</strong>
      {!partial && <button className="pg-outline" onClick={() => download("project.zip", makeZip(files))}>
        <Download /> Download ZIP
      </button>}
    </div>
    {partial && <p>Some files are incomplete. Use the <a href="/cli">CLI</a> for the full project.</p>}
    <input aria-label="Filter generated files" placeholder="Find a file by path" type="search" value={filter}
      onChange={event => setFilter(event.target.value)} />
    {file ? <>
      <select aria-label="Generated file" value={file.path} onChange={event => setPath(event.target.value)}>
        {hits.map(f => <option key={f.path}>{f.path}</option>)}
      </select>
      <div className="pg-row">
        <span><FileCode2 /> {file.truncated ? "Partial preview" : file.path.split("/").pop()}</span>
        <span>
          <CopyText value={file.content} />
          {!file.truncated && <button aria-label="Download file" title="Download file"
            onClick={() => download(file.path.split("/").pop()!, file.content)}><Download /></button>}
        </span>
      </div>
      <pre key={file.path} tabIndex={0} className="pg-file">{file.content || "(empty file)"}</pre>
    </> : <p>No files match this path.</p>}
  </>;
}

type Jump = (line: number) => void;

function Line({ jump, line, children }: { jump?: Jump; line?: number; children?: ReactNode }) {
  if (!line) return children;
  return <button disabled={!jump} className="pg-link" onClick={() => jump?.(line)}>
    Line {line} {children}
  </button>;
}

function Checks({ checks, jump }: { checks: CheckResult[]; jump?: Jump }) {
  const passed = checks.filter(c => c.status === "sat");
  const failures = checks.filter(c => c.status !== "sat");
  return <>
    <p>{passed.length} of {checks.length} checks passed. {checks.some(c => c.trust === "best-effort")
      && "Some checks use a best-effort encoding."}</p>
    {[...failures, ...passed].map(c => {
      const d = c.diagnostic;
      const ok = c.status === "sat";
      const fail = c.status === "unsat";
      const line = d?.primarySpan?.startLine ?? c.sourceSpans?.[0]?.startLine;
      return <details className="pg-check" key={c.id} open={!ok}>
        <summary><span className={ok ? "pg-ok" : fail ? "pg-error" : "pg-warning"}>
          {ok ? "Pass" : fail ? "Fail" : c.status}</span> <code>{c.id}</code></summary>
        <p>{c.tool} · {c.trust} <Line jump={jump} line={line} /></p>
        <p>{d?.message || c.detail}</p>
        {d?.narrative && <pre>{d.narrative}</pre>}
        {d?.relatedSpans?.map(({ span, note }, i) => <Line key={i} jump={jump} line={span.startLine}>{note}</Line>)}
        {d?.suggestion && <p>{d.suggestion}</p>}
      </details>;
    })}
  </>;
}

export function Results({ data, jump }: { data: ReturnType<typeof parseResult>; jump?: Jump }) {
  const { log, files, checks, issues, error } = data;
  const structured = !!(checks.length || files?.length || issues.length);
  return <>
    {error && (!structured || !error.startsWith("Compiler exited")) && <p className="pg-error">{error}</p>}
    {files?.length ? <Files files={files} total={data.totalFiles} />
      : checks.length ? <Checks checks={checks} jump={jump} />
      : issues.map(({ line, message }, i) => <div key={i}><Line line={line} jump={jump} /><p>{message}</p></div>)}
    {log && (structured
      ? <details><summary>Compiler output</summary><CopyText value={log} /><pre>{log}</pre></details>
      : <><pre>{log}</pre><div className="pg-row"><CopyText value={log} />
        <button onClick={() => download("output.txt", log)}><Download /> Save output</button></div></>)}
  </>;
}
