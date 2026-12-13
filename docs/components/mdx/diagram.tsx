import { ImageZoom } from "fumadocs-ui/components/image-zoom";

type Props = { svg: string; label: string; kind: "railroad" | "mermaid" };

export function Diagram({ svg, label, kind }: Props) {
  const box = /viewBox="([^"]+)"/.exec(svg)?.[1].split(/\s+/).map(Number);
  const width = Math.ceil(box?.[2] ?? 640);
  const height = Math.ceil(box?.[3] ?? 320);
  const src = "data:image/svg+xml;charset=utf-8," + encodeURIComponent(
    svg.replace("<svg ", '<svg style="background:white" ' +
      (svg.includes("xmlns=") ? "" : 'xmlns="http://www.w3.org/2000/svg" '))
  );
  return (
    <figure className={`fd-${kind} not-prose my-4 grid justify-items-center overflow-auto rounded-xl border bg-white p-4 dark:invert`}>
      <ImageZoom src={src} width={width} height={height} alt={label}
        className="h-auto max-h-[72vh] max-w-full object-contain" />
    </figure>
  );
}
