"use client";
export default function ErrorPage({ reset }: { reset: () => void }) {
  return (
    <main className="standalone-error">
      <h1>Un problème est survenu.</h1>
      <p>Vos données enregistrées restent dans ce navigateur.</p>
      <button className="btn btn-primary" onClick={reset}>
        Réessayer
      </button>
    </main>
  );
}
