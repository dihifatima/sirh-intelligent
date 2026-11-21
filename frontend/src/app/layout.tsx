import type { Metadata } from "next";
import { DemoProvider } from "@/components/demo-provider";
import "./globals.css";
export const metadata: Metadata = {
  title: {
    default: "SIRH Intelligent — Talent Search",
    template: "%s | Talent Search",
  },
  description:
    "Talent Search, scénario B : une base commune de talents, un dépôt public de CV et une recherche en langage naturel avec matching explicable simulé.",
  robots: { index: false, follow: false },
};
export default function RootLayout({
  children,
}: Readonly<{ children: React.ReactNode }>) {
  return (
    <html lang="fr">
      <body>
        <DemoProvider>{children}</DemoProvider>
      </body>
    </html>
  );
}
