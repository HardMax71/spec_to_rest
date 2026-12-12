import { Provider } from "@/components/provider";
import type { ReactNode } from "react";
import type { Metadata } from "next";
import "./global.css";

export const metadata: Metadata = {
  metadataBase: new URL("https://spec-to-rest-site.fly.dev/"),
  title: {
    template: "%s | Vowfox",
    default: "Vowfox documentation",
  },
  description:
    "Learn how to use Vowfox to verify behavioral specifications and generate REST services in Python, Go, and TypeScript.",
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
