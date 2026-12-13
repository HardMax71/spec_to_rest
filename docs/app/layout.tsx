import { Provider } from "@/components/provider";
import type { ReactNode } from "react";
import type { Metadata } from "next";
import "./global.css";

export const metadata: Metadata = {
  metadataBase: new URL("https://vowfox-site.fly.dev/"),
  title: {
    template: "%s | Vowfox",
    default: "Vowfox documentation",
  },
  description:
    "Write service rules, check them for contradictions and generate a REST project in Python, Go or TypeScript.",
};

export default function RootLayout({ children }: { children: ReactNode }) {
  return (
    <html lang="en" suppressHydrationWarning>
      <body>
        <Provider>{children}</Provider>
      </body>
    </html>
  );
}
