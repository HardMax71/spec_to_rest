import { parseMermaid, renderMermaidSVG } from "beautiful-mermaid";
import { instance, type Graph } from "@viz-js/viz";
import { Diagram } from "./diagram";

let engine: ReturnType<typeof instance> | undefined;

function wrap(text: string) {
  return text.replace(/<br\s*\/?>|\\n/gi, "\n").split("\n")
    .map(line => line.replace(/(.{1,26})(?: +|$)/g, "$1\n").trim()).join("\n");
}

async function flowchart(chart: string) {
  const parsed = parseMermaid(chart);
  const viz = await (engine ??= instance());
  const graph: Graph = {
    directed: true,
    graphAttributes: {
      rankdir: parsed.direction === "TD" ? "TB" : parsed.direction,
      nodesep: 0.34, ranksep: 0.45, pad: 0.12, splines: "spline", bgcolor: "transparent",
    },
    nodeAttributes: {
      shape: "box", style: "rounded,filled", fontname: "Arial", fontsize: 14,
      margin: "0.19,0.12", penwidth: 1.15, color: "#9399a8", fillcolor: "#f8f9fc", fontcolor: "#161b28",
    },
    edgeAttributes: { fontname: "Arial", fontsize: 13, arrowsize: 0.72, penwidth: 1.45, color: "#535972", fontcolor: "#3d425b" },
    nodes: [...parsed.nodes.values()].map(({ id, label, shape }) => ({
      name: id, attributes: {
        label: wrap(label),
        shape: shape === "diamond" ? "diamond" : shape === "cylinder" ? "cylinder" : "box",
        fillcolor: shape === "diamond" ? "#eeebff" : "#f8f9fc",
      },
    })),
    edges: parsed.edges.map(edge => ({
      tail: edge.source, head: edge.target,
      attributes: {
        label: edge.label ? " " + wrap(edge.label) + " " : "",
        dir: edge.hasArrowStart ? edge.hasArrowEnd ? "both" : "back" : edge.hasArrowEnd ? "forward" : "none",
        style: edge.style === "dotted" ? "dashed" : "solid",
      },
    })),
  };
  const render = () => viz.renderString(graph, { engine: "dot", format: "svg" });
  let svg = render();
  const width = Number(/width="(\d+)pt"/.exec(svg)?.[1]);
  if (width > 680 && parsed.direction === "LR") {
    graph.graphAttributes!.rankdir = "TB";
    svg = render();
  }
  const connected = new Set(parsed.edges.flatMap(edge => [edge.source, edge.target]));
  const isolated = [...parsed.nodes.values()].filter(node => !connected.has(node.id));
  const label = parsed.edges.map(({ source, target, label }) =>
    [parsed.nodes.get(source)?.label, label, parsed.nodes.get(target)?.label].filter(Boolean).join(" to ")
  ).concat(isolated.map(node => node.label)).join(". ").replace(/<br\s*\/?>/gi, " ");
  return { svg: svg.slice(svg.indexOf("<svg")).replace(/ id="(?:graph|node|edge)\d+"/g, "")
    .replace(/(\d+)pt"/g, '$1px"'), label };
}

export async function Mermaid({ chart }: { chart: string }) {
  if (/^\s*(?:graph|flowchart)\s/m.test(chart) && !/^\s*subgraph\s/m.test(chart)) {
    const drawing = await flowchart(chart);
    return <Diagram kind="mermaid" {...drawing} />;
  }
  const svg = renderMermaidSVG(chart, {
    bg: "#fff", fg: "#222333", line: "#555978", accent: "#5145bc",
  });
  const label = chart.match(/^\s*accTitle:\s*(.+)$/m)?.[1] ?? "Mermaid diagram";
  return <Diagram kind="mermaid" svg={svg} label={label} />;
}
