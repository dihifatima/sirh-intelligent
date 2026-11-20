"use client";
import { useEffect, useState, type ReactNode } from "react";
import { usePathname, useRouter } from "next/navigation";
import { useDemo } from "./demo-provider";
import { AppShell } from "./app-shell";
export function BusinessWorkspace({ children }: { children: ReactNode }) {
  if (process.env.NEXT_PUBLIC_CANDIDATES_MODE === "api") return <ApiBusinessWorkspace>{children}</ApiBusinessWorkspace>;
  return <DemoBusinessWorkspace>{children}</DemoBusinessWorkspace>;
}
function ApiBusinessWorkspace({ children }: { children: ReactNode }) {
  const router = useRouter();
  const pathname = usePathname();
  const [authenticated, setAuthenticated] = useState(false);
  useEffect(() => {
    let active = true;
    fetch("/api/auth/session", { cache: "no-store" }).then((response) => {
      if (!active) return;
      if (response.ok) setAuthenticated(true);
      else router.replace("/connexion");
    }).catch(() => { if (active) router.replace("/connexion"); });
    const expired = () => { setAuthenticated(false); router.replace("/connexion"); };
    window.addEventListener("sirh:session-expired", expired);
    return () => { active = false; window.removeEventListener("sirh:session-expired", expired); };
  }, [pathname, router]);
  if (!authenticated) return <main className="page-loading" role="status">Vérification de la session Conseiller…</main>;
  return <AppShell role="recruteur">{children}</AppShell>;
}
function DemoBusinessWorkspace({ children }: { children: ReactNode }) {
  const { data, ready } = useDemo();
  const router = useRouter();
  const connected = data.session?.role === "recruteur";
  useEffect(() => {
    if (ready && !connected) router.replace("/connexion");
  }, [ready, connected, router]);
  if (!ready || !connected)
    return (
      <main className="page-loading" role="status">
        Préparation de la session de démonstration…
      </main>
    );
  return <AppShell role="recruteur">{children}</AppShell>;
}
