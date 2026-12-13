"use client";

import { useEffect, useRef, type RefObject } from "react";
import { basicSetup } from "codemirror";
import { EditorState } from "@codemirror/state";
import { EditorView, keymap } from "@codemirror/view";
import { HighlightStyle, StreamLanguage, syntaxHighlighting } from "@codemirror/language";
import { lintGutter, setDiagnostics } from "@codemirror/lint";
import { tags } from "@lezer/highlight";
import type { Issue } from "./results";

const specLanguage = StreamLanguage.define({
  token(stream) {
    if (stream.eatSpace()) return null;
    if (stream.match(/\/\/.*/)) return "lineComment";
    if (stream.match(/"(?:\\.|[^"\\])*"?/)) return "string";
    if (stream.match(/\d+/)) return "number";
    if (stream.match(/(?:true|false|none)\b/)) return "bool";
    if (stream.match(/(?:service|operation|entity|type|state|invariant|input|output|requires|ensures|conventions|where|enum|let|in|if|then|else|some|no|all|lone|one|and|or|not|implies|pre|exists|forall|import)\b/)) return "keyword";
    if (stream.match(/[A-Z]\w*/)) return "typeName";
    if (stream.match(/\w+'?/)) return "variableName";
    stream.next();
    return null;
  },
});
const colors = HighlightStyle.define([
  { tag: tags.keyword, color: "var(--pg-accent)", fontWeight: "550" },
  { tag: tags.typeName, color: "var(--pg-type)" },
  { tag: [tags.string, tags.bool, tags.number], color: "var(--pg-literal)" },
  { tag: tags.lineComment, color: "var(--color-fd-muted-foreground)", fontStyle: "italic" },
]);

export function goToLine(view: EditorView, n: number) {
  const pos = view.state.doc.line(Math.min(view.state.doc.lines, Math.max(n, 1))).from;
  view.dispatch({ selection: { anchor: pos }, effects: EditorView.scrollIntoView(pos, { y: "center" }) });
  view.focus();
}

type Props = {
  editor: RefObject<EditorView | null>;
  value: string;
  onEdit: (text: string) => void;
  issues: Issue[];
};

export function SpecEditor({ editor, value, onEdit, issues }: Props) {
  const host = useRef<HTMLDivElement>(null);
  const initial = useRef(value);
  useEffect(() => {
    const view = new EditorView({
      parent: host.current!,
      doc: initial.current,
      extensions: [
        basicSetup, specLanguage, syntaxHighlighting(colors), lintGutter(),
        EditorState.tabSize.of(2), EditorView.lineWrapping,
        EditorView.contentAttributes.of({ "aria-label": "Specification", spellcheck: "false" }),
        keymap.of([{ key: "Mod-Enter", run: () => true }]),
        EditorView.updateListener.of(update => {
          if (update.docChanged) onEdit(update.state.doc.toString());
        }),
      ],
    });
    editor.current = view;
    return () => { view.destroy(); editor.current = null; };
  }, [editor, onEdit]);
  useEffect(() => {
    const view = editor.current;
    if (!view) return;
    if (view.state.doc.toString() !== value) {
      view.dispatch({ changes: { from: 0, to: view.state.doc.length, insert: value } });
    }
    const { state } = view;
    view.dispatch(setDiagnostics(state, issues.flatMap(({ line, message, warning }) => {
      if (!line || line > state.doc.lines) return [];
      const { from, to, text } = state.doc.line(line);
      return [{ from: from + text.length - text.trimStart().length, to, message,
        severity: warning ? "warning" as const : "error" as const }];
    })));
  }, [value, issues, editor]);
  return <div ref={host} className="pg-editor" />;
}
