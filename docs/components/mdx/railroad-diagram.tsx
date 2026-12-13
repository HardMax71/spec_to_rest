import fs from "node:fs";
import path from "node:path";
import { Diagram } from "./diagram";

export function RailroadDiagram({ name, alt }: { name: string; alt: string }) {
  const file = path.join(process.cwd(), "public", "grammar", `${name}.svg`);
  return <Diagram kind="railroad" svg={fs.readFileSync(file, "utf8")} label={alt} />;
}
