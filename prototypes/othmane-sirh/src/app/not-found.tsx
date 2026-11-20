import Link from "next/link";
export default function NotFound() {
  return (
    <main className="standalone-error">
      <span className="eyebrow">ERREUR 404</span>
      <h1>Cette page est introuvable.</h1>
      <p>Retrouvez vos talents et vos opportunités depuis l’accueil.</p>
      <Link className="btn btn-primary" href="/">
        Revenir à l’accueil
      </Link>
    </main>
  );
}
