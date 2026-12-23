"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { Badge, Button, Card, Empty, PageHeader } from "@/components/ui";
import { CandidateApiError } from "@/services/candidates-api";
import {
  getEnrichmentRun,
  listEnrichmentRuns,
  startEnrichment,
  type EnrichmentRun,
} from "@/services/enrichment-api";

const statusLabels: Record<string, string> = {
  QUEUED: "En attente",
  RUNNING: "Extraction en cours",
  SUCCEEDED: "Terminé",
  FAILED: "Échec",
};

function statusTone(status: string) {
  if (status === "SUCCEEDED") return "green" as const;
  if (status === "FAILED") return "red" as const;
  return "blue" as const;
}

function RunSummary({ run }: { run: EnrichmentRun }) {
  return (
    <div className="mt-4 space-y-1 text-sm">
      <p>
        <Badge tone={statusTone(run.status)}>{statusLabels[run.status] ?? run.status}</Badge>
        <span className="ml-2">« {run.query} »{run.location ? ` — ${run.location}` : ""}</span>
      </p>
      <p>
        Profils demandés : {run.requestedProfiles}
        {run.foundProfiles !== null && <> · trouvés : {run.foundProfiles}</>}
        {run.importedProfiles !== null && <> · importés : {run.importedProfiles}</>}
        {run.duplicateProfiles !== null && <> · doublons : {run.duplicateProfiles}</>}
        {run.skippedProfiles !== null && <> · ignorés : {run.skippedProfiles}</>}
        {run.costUsd !== null && <> · coût : {Number(run.costUsd).toFixed(3)} $</>}
      </p>
      {run.error && <p role="alert" className="form-error">{run.error}</p>}
    </div>
  );
}

export function EnrichmentPage() {
  const [query, setQuery] = useState("");
  const [location, setLocation] = useState("");
  const [maxProfiles, setMaxProfiles] = useState(100);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [run, setRun] = useState<EnrichmentRun | null>(null);
  const [history, setHistory] = useState<EnrichmentRun[]>([]);
  const runId = useRef<number | null>(null);

  const loadHistory = useCallback(() => {
    listEnrichmentRuns().then(setHistory).catch(() => setHistory([]));
  }, []);

  useEffect(() => {
    loadHistory();
  }, [loadHistory]);

  useEffect(() => {
    if (!runId.current) return;
    const id = runId.current;
    const timer = setInterval(() => {
      getEnrichmentRun(id).then((value) => {
        setRun(value);
        if (value.status === "SUCCEEDED" || value.status === "FAILED") {
          clearInterval(timer);
          runId.current = null;
          setBusy(false);
          loadHistory();
        }
      }).catch(() => {
        clearInterval(timer);
        runId.current = null;
        setBusy(false);
      });
    }, 4000);
    return () => clearInterval(timer);
  }, [run, loadHistory]);

  async function submit(event: React.FormEvent) {
    event.preventDefault();
    setError("");
    setRun(null);
    setBusy(true);
    try {
      const started = await startEnrichment({ query, location, maxProfiles });
      runId.current = started.runId;
      setRun({
        id: started.runId, status: "QUEUED", provider: "APIFY",
        query, location: location || null, requestedProfiles: maxProfiles,
        foundProfiles: null, importedProfiles: null, duplicateProfiles: null,
        skippedProfiles: null, costUsd: null, error: null,
        startedAt: new Date().toISOString(), finishedAt: null,
      });
    } catch (reason) {
      setBusy(false);
      setError(reason instanceof CandidateApiError ? reason.message : "Enrichissement indisponible.");
    }
  }

  return (
    <div className="intelligent-search-page">
      <PageHeader
        eyebrow="ENRICHISSEMENT"
        title="Enrichir la base depuis LinkedIn"
        description="Une recherche est envoyée au fournisseur, qui renvoie des profils complets. Chaque profil importé devient un candidat avec ses preuves, sa provenance et son CV."
      />
      <Card title="Nouvelle extraction">
        <form onSubmit={submit} className="space-y-3">
          <label className="block">
            <span className="text-sm font-medium">Requête</span>
            <input
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              placeholder="Developpeur Java"
              maxLength={300}
              required
              className="mt-1 w-full rounded border px-3 py-2"
            />
          </label>
          <label className="block">
            <span className="text-sm font-medium">Localisation (optionnelle)</span>
            <input
              value={location}
              onChange={(event) => setLocation(event.target.value)}
              placeholder="Casablanca, Morocco"
              maxLength={120}
              className="mt-1 w-full rounded border px-3 py-2"
            />
          </label>
          <label className="block">
            <span className="text-sm font-medium">Profils à analyser (1 à 350)</span>
            <input
              type="number"
              min={1}
              max={350}
              value={maxProfiles}
              onChange={(event) => setMaxProfiles(Number(event.target.value))}
              className="mt-1 w-32 rounded border px-3 py-2"
            />
          </label>
          <p className="text-sm text-muted">
            Coût estimé : {((Math.ceil(Math.max(1, maxProfiles) / 25) * 0.1) + Math.max(1, maxProfiles) * 0.01).toFixed(2)} $
            (0,10 $ par page de 25 résultats + 0,01 $ par profil, recherche d&apos;email incluse).
            Les coordonnées réelles (e-mail, téléphone) trouvées par le fournisseur sont importées ; lorsqu&apos;elles sont absentes, elles restent « Non disponible » et aucune donnée fictive n&apos;est générée.
          </p>
          <Button type="submit" disabled={busy || !query.trim()}>
            {busy ? "Extraction en cours…" : "Lancer l'extraction"}
          </Button>
          {error && <p role="alert" className="form-error">{error}</p>}
        </form>
        {run && <RunSummary run={run} />}
      </Card>
      <Card title="Dernières extractions" subtitle="Traçabilité des appels au fournisseur">
        {history.length === 0 ? (
          <Empty title="Aucune extraction" description="Lancez une première recherche pour enrichir la base." />
        ) : (
          <ul className="space-y-3">
            {history.map((item) => (
              <li key={item.id}>
                <RunSummary run={item} />
              </li>
            ))}
          </ul>
        )}
      </Card>
    </div>
  );
}
