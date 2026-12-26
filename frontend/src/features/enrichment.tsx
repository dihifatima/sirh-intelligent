"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import {
  ArrowRight,
  ChevronDown,
  Globe,
  RefreshCw,
  RotateCcw,
} from "lucide-react";
import { ActionLink, Badge, Button } from "@/components/ui";
import { CandidateApiError } from "@/services/candidates-api";
import {
  getEnrichmentRun,
  listEnrichmentRuns,
  replayApifyRun,
  replayEnrichmentRun,
  startEnrichment,
  type EnrichmentRun,
} from "@/services/enrichment-api";

const statusLabels: Record<string, string> = {
  QUEUED: "En file d’attente",
  RUNNING: "Collecte et indexation V2…",
  SUCCEEDED: "Terminé",
  FAILED: "Échec",
};

function statusTone(status: string) {
  if (status === "SUCCEEDED") return "green" as const;
  if (status === "FAILED") return "red" as const;
  return "blue" as const;
}

function formatRunDate(iso: string | null): string {
  if (!iso) return "";
  try {
    return new Date(iso).toLocaleString("fr-FR", {
      day: "2-digit",
      month: "short",
      hour: "2-digit",
      minute: "2-digit",
    });
  } catch {
    return "";
  }
}

function RunMetricsLine({ run }: { run: EnrichmentRun }) {
  const parts = [
    `${run.requestedProfiles} demandés`,
    run.foundProfiles !== null ? `${run.foundProfiles} trouvés` : null,
    run.importedProfiles !== null ? `${run.importedProfiles} importés` : null,
    run.duplicateProfiles !== null && run.duplicateProfiles > 0
      ? `${run.duplicateProfiles} doublons`
      : null,
    run.skippedProfiles !== null && run.skippedProfiles > 0
      ? `${run.skippedProfiles} ignorés`
      : null,
    run.costUsd !== null ? `${Number(run.costUsd).toFixed(3)} $` : null,
  ].filter(Boolean);
  return <p className="v2-enrich-metrics">{parts.join(" · ")}</p>;
}

export function EnrichmentPage() {
  const [query, setQuery] = useState("");
  const [location, setLocation] = useState("");
  const [currentJobTitle, setCurrentJobTitle] = useState("");
  const [maxProfiles, setMaxProfiles] = useState(25);
  const [replayIdInput, setReplayIdInput] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [run, setRun] = useState<EnrichmentRun | null>(null);
  const [history, setHistory] = useState<EnrichmentRun[]>([]);
  const [loadingHistory, setLoadingHistory] = useState(true);
  const pollingRunId = useRef<number | null>(null);

  const loadHistory = useCallback(() => {
    listEnrichmentRuns()
      .then((items) => setHistory(items))
      .catch(() => setHistory([]))
      .finally(() => setLoadingHistory(false));
  }, []);

  useEffect(() => {
    loadHistory();
  }, [loadHistory]);

  useEffect(() => {
    if (!pollingRunId.current) return;
    const id = pollingRunId.current;
    const timer = setInterval(() => {
      getEnrichmentRun(id)
        .then((value) => {
          setRun(value);
          if (value.status === "SUCCEEDED" || value.status === "FAILED") {
            clearInterval(timer);
            pollingRunId.current = null;
            setBusy(false);
            loadHistory();
          }
        })
        .catch(() => {
          clearInterval(timer);
          pollingRunId.current = null;
          setBusy(false);
        });
    }, 3500);
    return () => clearInterval(timer);
  }, [run, loadHistory]);

  function beginTracking(runId: number, seed: Partial<EnrichmentRun>) {
    pollingRunId.current = runId;
    setRun({
      id: runId,
      status: "QUEUED",
      provider: seed.provider ?? "APIFY",
      query: seed.query ?? null,
      location: seed.location ?? null,
      requestedProfiles: seed.requestedProfiles ?? maxProfiles,
      foundProfiles: null,
      importedProfiles: null,
      duplicateProfiles: null,
      skippedProfiles: null,
      costUsd: null,
      apifyRunId: seed.apifyRunId ?? null,
      error: null,
      startedAt: new Date().toISOString(),
      finishedAt: null,
    });
  }

  async function handleStart(event: React.FormEvent) {
    event.preventDefault();
    setError("");
    setRun(null);
    setBusy(true);
    try {
      const started = await startEnrichment({
        query: query.trim(),
        location: location.trim() || undefined,
        currentJobTitle: currentJobTitle.trim() || undefined,
        maxProfiles,
      });
      beginTracking(started.runId, {
        provider: "APIFY",
        query: query.trim(),
        location: location.trim() || null,
        requestedProfiles: maxProfiles,
      });
    } catch (reason) {
      setBusy(false);
      setError(
        reason instanceof CandidateApiError ? reason.message : "Enrichissement indisponible.",
      );
    }
  }

  async function handleReplayExisting(source: EnrichmentRun) {
    setError("");
    setRun(null);
    setBusy(true);
    try {
      const started = await replayEnrichmentRun(source.id);
      beginTracking(started.runId, {
        provider: "APIFY_REPLAY",
        query: source.query,
        location: source.location,
        requestedProfiles: source.requestedProfiles,
        apifyRunId: source.apifyRunId,
      });
    } catch (reason) {
      setBusy(false);
      setError(
        reason instanceof CandidateApiError ? reason.message : "Reprise du run indisponible.",
      );
    }
  }

  async function handleReplayByApifyId(event: React.FormEvent) {
    event.preventDefault();
    const clean = replayIdInput.trim();
    if (!clean) return;
    setError("");
    setRun(null);
    setBusy(true);
    try {
      const started = await replayApifyRun(clean);
      beginTracking(started.runId, {
        provider: "APIFY_REPLAY",
        query: `Reprise Apify ${clean}`,
        apifyRunId: clean,
      });
      setReplayIdInput("");
    } catch (reason) {
      setBusy(false);
      setError(
        reason instanceof CandidateApiError ? reason.message : "Reprise du dataset indisponible.",
      );
    }
  }

  const safeProfiles = Math.max(1, Math.min(350, Number.isFinite(maxProfiles) ? maxProfiles : 1));
  const estimatedCost = (Math.ceil(safeProfiles / 25) * 0.1 + safeProfiles * 0.01).toFixed(2);
  const isRunning = run !== null && (run.status === "QUEUED" || run.status === "RUNNING");

  return (
    <div className="v2-enrich-page">
      <header className="v2-import-header">
        <h1>Enrichir depuis LinkedIn</h1>
        <p>
          Collectez des profils LinkedIn via Apify et indexez-les directement dans votre base V2
          (expériences, compétences, langues et vecteurs sémantiques) sans appel LLM supplémentaire.
        </p>
      </header>

      <section className="v2-import-card" aria-label="Paramètres de collecte LinkedIn">
        {error && (
          <div className="v2-import-error" role="alert">
            <p>{error}</p>
          </div>
        )}

        <form onSubmit={handleStart} className="v2-enrich-form">
          <div className="v2-enrich-grid">
            <label className="v2-enrich-field v2-enrich-field-wide">
              <span>Mots-clés de recherche</span>
              <input
                value={query}
                onChange={(event) => setQuery(event.target.value)}
                placeholder="Ex. Développeur Java Spring Boot"
                maxLength={300}
                required
                disabled={busy}
              />
            </label>

            <label className="v2-enrich-field">
              <span>Localisation (optionnelle)</span>
              <input
                value={location}
                onChange={(event) => setLocation(event.target.value)}
                placeholder="Ex. Casablanca, Morocco"
                maxLength={120}
                disabled={busy}
              />
            </label>

            <label className="v2-enrich-field">
              <span>Poste actuel (optionnel)</span>
              <input
                value={currentJobTitle}
                onChange={(event) => setCurrentJobTitle(event.target.value)}
                placeholder="Ex. Backend Engineer"
                maxLength={120}
                disabled={busy}
              />
            </label>

            <label className="v2-enrich-field v2-enrich-field-compact">
              <span>Profils (1 à 350)</span>
              <input
                type="number"
                min={1}
                max={350}
                value={maxProfiles}
                onChange={(event) => setMaxProfiles(Number(event.target.value))}
                disabled={busy}
              />
            </label>
          </div>

          <p className="v2-enrich-note">
            Coût estimé : <strong>{estimatedCost} $</strong> (0,10 $ / page de 25 résultats + 0,01 $
            / profil, recherche d’e-mail incluse). Seules les coordonnées réelles sont conservées ;
            aucune donnée fictive n’est générée.
          </p>

          <div className="v2-import-footer">
            <ActionLink href="/app/talents" variant="secondary">
              Voir les talents
            </ActionLink>
            <Button type="submit" busy={busy} disabled={busy || !query.trim()}>
              {busy ? "Collecte en cours…" : "Lancer la collecte"}
              {!busy && <ArrowRight size={15} aria-hidden="true" />}
            </Button>
          </div>
        </form>

        <details className="v2-enrich-replay-drawer">
          <summary>
            <ChevronDown size={15} aria-hidden="true" className="v2-import-chevron" />
            <span>Rejouer un dataset Apify existant (0 $ de scraping)</span>
          </summary>
          <form onSubmit={handleReplayByApifyId} className="v2-enrich-replay-form">
            <input
              value={replayIdInput}
              onChange={(event) => setReplayIdInput(event.target.value)}
              placeholder="Identifiant de run Apify (ex. H7k2xP9qR3tW1mN4)"
              maxLength={64}
              disabled={busy}
              aria-label="Identifiant de run Apify"
            />
            <Button type="submit" variant="secondary" disabled={busy || !replayIdInput.trim()}>
              <RotateCcw size={14} aria-hidden="true" />
              Réimporter ce dataset
            </Button>
          </form>
        </details>

        {run && (
          <div className="v2-enrich-active" role="status">
            <div className="v2-import-processing-head">
              {isRunning ? (
                <span className="v2-status-dot" aria-hidden="true" />
              ) : (
                <Globe size={18} aria-hidden="true" className="v2-enrich-globe" />
              )}
              <div>
                <div className="v2-enrich-run-title">
                  <Badge tone={statusTone(run.status)}>
                    {statusLabels[run.status] ?? run.status}
                  </Badge>
                  <strong>
                    {run.query || `Run #${run.id}`}
                    {run.location ? ` — ${run.location}` : ""}
                  </strong>
                </div>
                <RunMetricsLine run={run} />
                {run.error && (
                  <p className="v2-enrich-run-error" role="alert">
                    {run.error}
                  </p>
                )}
              </div>
            </div>

            {isRunning && (
              <div className="v2-import-skeleton-preview" aria-hidden="true">
                <div className="v2-skel v2-import-skel-title" />
                <div className="v2-skel v2-import-skel-sub" />
              </div>
            )}

            {run.status === "SUCCEEDED" && (run.importedProfiles ?? 0) > 0 && (
              <div className="v2-enrich-done-actions">
                <ActionLink href="/app/talents" variant="primary">
                  Ouvrir la base de talents
                  <ArrowRight size={15} aria-hidden="true" />
                </ActionLink>
                <ActionLink href="/app/recherche" variant="secondary">
                  Rechercher dans les profils
                </ActionLink>
              </div>
            )}
          </div>
        )}
      </section>

      <section className="v2-import-card v2-enrich-history" aria-label="Historique des collectes">
        <div className="v2-enrich-history-head">
          <h2>Dernières collectes</h2>
          <button
            type="button"
            className="v2-enrich-refresh"
            onClick={loadHistory}
            disabled={loadingHistory}
          >
            <RefreshCw size={14} aria-hidden="true" />
            Actualiser
          </button>
        </div>

        {loadingHistory ? (
          <div className="v2-enrich-history-skeleton" aria-busy="true">
            <div className="v2-skel v2-enrich-skel-row" />
            <div className="v2-skel v2-enrich-skel-row" />
            <div className="v2-skel v2-enrich-skel-row" />
          </div>
        ) : history.length === 0 ? (
          <p className="v2-enrich-empty">
            Aucune collecte enregistrée pour le moment. Lancez une recherche ci-dessus ou rejouez un
            identifiant de run Apify.
          </p>
        ) : (
          <ul className="v2-enrich-list">
            {history.map((item) => (
              <li key={item.id} className="v2-enrich-list-item">
                <div className="v2-enrich-list-main">
                  <div className="v2-enrich-run-title">
                    <Badge tone={statusTone(item.status)}>
                      {statusLabels[item.status] ?? item.status}
                    </Badge>
                    <strong>
                      {item.query || `Run #${item.id}`}
                      {item.location ? ` — ${item.location}` : ""}
                    </strong>
                    {item.provider === "APIFY_REPLAY" && (
                      <span className="v2-enrich-tag">Reprise</span>
                    )}
                  </div>
                  <RunMetricsLine run={item} />
                  {item.error && <p className="v2-enrich-run-error">{item.error}</p>}
                </div>
                <div className="v2-enrich-list-side">
                  <span className="v2-enrich-date">{formatRunDate(item.startedAt)}</span>
                  {item.apifyRunId && (
                    <button
                      type="button"
                      className="v2-enrich-replay-btn"
                      onClick={() => void handleReplayExisting(item)}
                      disabled={busy}
                      title={`Réimporter le dataset Apify ${item.apifyRunId}`}
                    >
                      <RotateCcw size={13} aria-hidden="true" />
                      Rejouer
                    </button>
                  )}
                </div>
              </li>
            ))}
          </ul>
        )}
      </section>
    </div>
  );
}
