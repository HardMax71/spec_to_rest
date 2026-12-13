import { createMDX } from "fumadocs-mdx/next";
import { resolve } from "node:path";

const withMDX = createMDX();

/** @type {import('next').NextConfig} */
const config = {
  output: "standalone",
  async redirects() {
    return ["python/fastapi", "go/chi", "ts/express"].flatMap((stack) =>
      ["postgres", "mysql", "sqlite"].map((db) => ({
        source: `/targets/${stack}/${db}`,
        destination: `/targets/${stack.split("/")[1]}#choose-a-database`,
        permanent: false,
      })),
    );
  },
  devIndicators: false,
  reactStrictMode: true,
  images: { unoptimized: true },
  turbopack: {
    root: resolve(import.meta.dirname),
  },
  experimental: {
    optimizePackageImports: ["lucide-react"],
  },
};

export default withMDX(config);
