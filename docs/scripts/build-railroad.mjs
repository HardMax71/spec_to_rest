import railroad from "railroad-diagrams";
const {
  Diagram,
  Sequence,
  Choice,
  ZeroOrMore,
  OneOrMore,
  Terminal,
  NonTerminal,
} = railroad;
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const outDir = path.resolve(here, "..", "public", "grammar");
fs.mkdirSync(outDir, { recursive: true });

const clause = (name, body) => Sequence(Terminal(name), Terminal(":"), body);
const list = (item) => OneOrMore(NonTerminal(item), Terminal(","));

const diagrams = {
  "operation-decl": Diagram(
    Terminal("operation"), NonTerminal("Name"), Terminal("{"),
    ZeroOrMore(Choice(0,
      clause("input", list("param")),
      clause("output", list("param")),
      clause("requires", OneOrMore(NonTerminal("expr"))),
      clause("ensures", OneOrMore(NonTerminal("expr"))),
      clause("requires_auth", list("scheme")),
    )),
    Terminal("}"),
  ),
  "service-toplevel": Diagram(
    Terminal("service"), NonTerminal("Name"), Terminal("{"),
    ZeroOrMore(Choice(0, ...[
      "entity", "enum", "type alias", "state", "operation", "transition",
      "invariant", "temporal", "fact", "function", "predicate", "conventions", "security",
    ].map((name) => NonTerminal(name)))),
    Terminal("}"),
  ),
  "expression-list": Diagram(
    Choice(0, Terminal("requires"), Terminal("ensures")),
    Terminal(":"), OneOrMore(NonTerminal("expr")),
  ),
};

const STYLE = `
<defs><style type="text/css">
svg.railroad-diagram { background-color: transparent; }
svg.railroad-diagram path { stroke-width: 2; stroke: currentColor; fill: none; }
svg.railroad-diagram text { font: 12px monospace; text-anchor: middle; fill: currentColor; }
svg.railroad-diagram text.diagram-text { font-size: 11px; }
svg.railroad-diagram rect { stroke-width: 2; stroke: currentColor; fill: none; }
svg.railroad-diagram rect.group-box { stroke: currentColor; stroke-dasharray: 10 5; fill: none; }
</style></defs>
`.trim();

for (const [name, diagram] of Object.entries(diagrams)) {
  const raw = diagram.toString();
  const svg = raw.replace(/<svg([^>]*)>/, `<svg$1>\n${STYLE}`);
  const out = path.join(outDir, `${name}.svg`);
  fs.writeFileSync(out, svg, "utf8");
  console.log(`wrote ${path.relative(process.cwd(), out)}`);
}
