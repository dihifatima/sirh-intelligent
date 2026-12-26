import type { Metadata } from "next";
import { Poppins } from "next/font/google";
import { DemoProvider } from "@/components/demo-provider";
import "./globals.css";

const poppins = Poppins({
  subsets: ["latin"],
  weight: ["400", "500", "600", "700"],
  variable: "--font-poppins",
  display: "swap",
});

export const metadata: Metadata = {
  title: {
    default: "SIRH Intelligent — Talent Search",
    template: "%s | Talent Search",
  },
  description:
    "Plateforme de recrutement SIRH Intelligent : base de talents structurée et recherche ancrée sur les preuves du CV.",
  robots: { index: false, follow: false },
};

export default function RootLayout({
  children,
}: Readonly<{ children: React.ReactNode }>) {
  return (
    <html lang="fr" className={poppins.variable}>
      <body className={poppins.className}>
        <DemoProvider>{children}</DemoProvider>
      </body>
    </html>
  );
}
