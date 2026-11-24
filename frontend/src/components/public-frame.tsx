import Link from "next/link";
import { Brand } from "./app-shell";
export function PublicFrame({ children }: { children: React.ReactNode }) {
  return (
    <div className="public-page">
      <header className="public-header">
        <Brand />
        <nav aria-label="Navigation publique">
          <Link href="/">Accueil</Link>
          <Link href="/connexion">Espace Conseiller</Link>
        </nav>
      </header>
      <main className="public-content">{children}</main>
      <footer className="public-footer">
        <Brand />
        <p>Prototype universitaire · Données fictives uniquement</p>
        <Link href="/">Retour à l’accueil</Link>
      </footer>
    </div>
  );
}
