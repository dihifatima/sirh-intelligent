"use client";

import { useCallback, useEffect, useState } from "react";
import {
  ArrowRight,
  Check,
  ChevronDown,
  Globe,
  Lightbulb,
  RefreshCw,
  RotateCcw,
} from "lucide-react";
import { ActionLink, Badge, Button } from "@/components/ui";
import { CandidateApiError } from "@/services/candidates-api";
import {
  getEnrichmentRun,
  getEnrichmentLimits,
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

const ENRICHMENT_TIPS = [
  "Zéro appel LLM supplémentaire : les profils LinkedIn structurés passent directement dans votre normalisation V2.",
  "Les profils déjà enregistrés sont reconnus automatiquement et jamais importés en doublon.",
  "Seules les coordonnées réelles sont conservées : aucune adresse e-mail ou numéro fictif n’est généré.",
  "Le rejeu d’un dataset disponible ne déclenche pas de nouveau scraping ; l’indexation peut utiliser le fournisseur d’embeddings.",
  "Dès l’import terminé, les profils LinkedIn apparaissent dans votre recherche hybride SQL + sémantique.",
];

function LinkedInCollectorArt() {
  return (
    <div className="v2-scanner-art v2-collector-art" aria-hidden="true">
      <svg viewBox="0 0 56 56" width="56" height="56" fill="none">
        {/* Radar discovery rings */}
        <circle
          cx="22"
          cy="28"
          r="15"
          stroke="#93b4f5"
          strokeWidth="1.3"
          className="v2-radar-ring-outer"
        />
        <circle
          cx="22"
          cy="28"
          r="9.5"
          stroke="#2868ea"
          strokeWidth="1.4"
          strokeOpacity="0.45"
          className="v2-radar-ring-inner"
        />
        {/* Globe / network core */}
        <circle cx="22" cy="28" r="6" fill="#eef4ff" stroke="#2868ea" strokeWidth="1.6" />
        <ellipse cx="22" cy="28" rx="2.8" ry="6" stroke="#2868ea" strokeWidth="1.2" />
        <line x1="16" y1="28" x2="28" y2="28" stroke="#2868ea" strokeWidth="1.2" />

        {/* Incoming LinkedIn profile card */}
        <g className="v2-collector-card">
          <rect
            x="29"
            y="14"
            width="21"
            height="26"
            rx="5"
            fill="#ffffff"
            stroke="#2868ea"
            strokeWidth="1.6"
          />
          <rect x="33" y="18.5" width="6" height="6" rx="2" fill="#dbeafe" />
          <rect x="41" y="19.5" width="5.5" height="2" rx="1" fill="#93b4f5" />
          <rect x="41" y="23" width="4" height="1.8" rx="0.9" fill="#d4e2f7" />
          <rect x="33" y="28" width="13" height="2" rx="1" fill="#e2eaf5" />
          <rect x="33" y="32.5" width="10" height="2" rx="1" fill="#e2eaf5" />
        </g>

        {/* Synced badge */}
        <g className="v2-scanner-badge">
          <circle cx="46" cy="40" r="6.8" fill="#2868ea" />
          <path
            d="M43.2 40.1L45.1 42L49 38.1"
            stroke="#ffffff"
            strokeWidth="1.8"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        </g>
      </svg>
    </div>
  );
}

function EnrichmentLiveLoader({ run }: { run: EnrichmentRun }) {
  const [elapsedMs, setElapsedMs] = useState(0);
  const [tipOffset, setTipOffset] = useState(0);
  const isReplay = run.provider === "APIFY_REPLAY";

  useEffect(() => {
    const startedAt = run.startedAt ? Date.parse(run.startedAt) : Date.now();
    const base = Number.isFinite(startedAt) ? startedAt : Date.now();
    const tick = () => setElapsedMs(Math.max(0, Date.now() - base));
    tick();
    const timer = window.setInterval(tick, 150);
    return () => window.clearInterval(timer);
  }, [run.id, run.startedAt]);

  const stages = [
    {
      id: "connect",
      label: "File d’attente",
      headline: "Collecte en attente…",
      detail: "Le traitement est dans la file d’attente du serveur.",
    },
    {
      id: "scrape",
      label: isReplay ? "Chargement" : "Collecte",
      headline: isReplay
        ? "Lecture des profils du dataset…"
        : "Exploration des profils LinkedIn correspondants…",
      detail: isReplay
        ? "Vérification des coordonnées réelles et filtrage des doublons."
        : "Récupération des parcours, compétences, langues et contacts publics.",
    },
    {
      id: "normalize",
      label: "Indexation V2",
      headline:
        run.foundProfiles !== null
          ? `Normalisation V2 de ${run.foundProfiles} profil${run.foundProfiles > 1 ? "s" : ""}…`
          : "Normalisation V2 et génération des vecteurs…",
      detail:
        "Conversion déterministe en faits normalisés et calcul des embeddings Qwen 4096-d.",
    },
  ];

  const elapsedSec = elapsedMs / 1000;
  // Only server-confirmed transitions, not elapsed time.
  const stageIndex = run.status === "QUEUED" ? 0 : run.foundProfiles !== null ? 2 : 1;
  const stage = stages[stageIndex];

  const autoTipStep = Math.floor(elapsedMs / 4200);
  const tipIndex = (run.id + autoTipStep + tipOffset) % ENRICHMENT_TIPS.length;
  const scanningCardIdx = Math.floor(elapsedMs / 1800) % 2;

  const pills = [
    run.query ? run.query : null,
    run.location ? run.location : null,
    isReplay ? "Reprise · 0 $ de scraping" : `${run.requestedProfiles} profils max`,
    run.foundProfiles !== null
      ? `${run.foundProfiles} trouvé${run.foundProfiles > 1 ? "s" : ""}`
      : null,
  ].filter((v): v is string => Boolean(v));

  return (
    <div
      className="v2-enrich-live-wrap"
      role="status"
      aria-live="polite"
      aria-label={`${stage.headline} ${stage.detail}`}
    >
      <div className="v2-loader-stage-card">
        <progress aria-label="Collecte en cours, progression indéterminée" className="w-full" />

        <div className="v2-loader-top">
          <LinkedInCollectorArt />
          <div className="v2-loader-copy">
            <div className="v2-loader-title-row">
              <strong key={stage.id} className="v2-loader-headline">
                {stage.headline}
              </strong>
              <span className="v2-loader-timer" aria-hidden="true">
                {elapsedSec.toFixed(1).replace(".", ",")} s
              </span>
            </div>
            <p key={`${stage.id}-detail`} className="v2-loader-detail">
              {stage.detail}
            </p>
          </div>
        </div>

        <ol className="v2-loader-steps" aria-label="Étapes de l’enrichissement LinkedIn">
          {stages.map((step, idx) => {
            const isDone = idx < stageIndex;
            const isActive = idx === stageIndex;
            return (
              <li
                key={step.id}
                className={`v2-loader-step ${isDone ? "is-done" : ""} ${isActive ? "is-active" : ""}`}
              >
                <span className="v2-loader-step-dot" aria-hidden="true">
                  {isDone ? <Check size={11} strokeWidth={3} /> : idx + 1}
                </span>
                <span>{step.label}</span>
              </li>
            );
          })}
        </ol>

        {pills.length > 0 && (
          <div className="v2-loader-signals" aria-label="Paramètres de la collecte en cours">
            <span className="v2-loader-signals-label">Collecte :</span>
            {pills.map((pill, idx) => (
              <span
                key={pill}
                className="v2-loader-signal-pill"
                style={{ animationDelay: `${idx * 70}ms` }}
              >
                {pill}
              </span>
            ))}
          </div>
        )}

        <button
          type="button"
          className="v2-loader-tip"
          onClick={() => setTipOffset((prev) => prev + 1)}
          title="Cliquer pour voir une autre astuce"
        >
          <Lightbulb size={14} aria-hidden="true" className="v2-loader-tip-icon" />
          <span key={tipIndex} className="v2-loader-tip-text">
            {ENRICHMENT_TIPS[tipIndex]}
          </span>
          <span className="v2-loader-tip-counter" aria-hidden="true">
            {tipIndex + 1}/{ENRICHMENT_TIPS.length}
          </span>
        </button>
      </div>

      <div className="v2-enrich-preview-grid" aria-hidden="true">
        {[0, 1].map((idx) => (
          <div
            key={idx}
            className={`v2-enrich-preview-card ${scanningCardIdx === idx ? "is-scanning" : ""}`}
            style={{ animationDelay: `${idx * 90}ms` }}
          >
            <div className="v2-enrich-preview-head">
              <div className="v2-skel v2-enrich-preview-avatar" />
              <div className="v2-enrich-preview-lines">
                <div className="v2-skel v2-enrich-preview-name" />
                <div className="v2-skel v2-enrich-preview-role" />
              </div>
              <span className="v2-enrich-preview-pill">LinkedIn</span>
            </div>
            <div className="v2-enrich-preview-tags">
              <div className="v2-skel v2-enrich-preview-tag" />
              <div className="v2-skel v2-enrich-preview-tag v2-enrich-preview-tag-lg" />
              <div className="v2-skel v2-enrich-preview-tag" />
            </div>
          </div>
        ))}
      </div>
    </div>
  );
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
    run.failedProfiles ? `${run.failedProfiles} en erreur` : null,
    run.notProcessedProfiles ? `${run.notProcessedProfiles} non traités` : null,
    run.costUsd !== null ? `Coût réel Apify : ${Number(run.costUsd).toFixed(3)} $`
      : run.status === "SUCCEEDED" || run.status === "FAILED" ? "Coût Apify non communiqué" : null,
  ].filter(Boolean);
  const reasons = [
    run.missingIdentityProfiles ? `${run.missingIdentityProfiles} sans identifiant` : null,
    run.missingEmailProfiles ? `${run.missingEmailProfiles} sans e-mail requis` : null,
    run.invalidProfiles ? `${run.invalidProfiles} sans contenu exploitable` : null,
  ].filter(Boolean);
  return (
    <>
      <p className="v2-enrich-metrics">{parts.join(" · ")}</p>
      {reasons.length > 0 && (
        <p className="v2-enrich-metrics">Motifs des profils ignorés : {reasons.join(" · ")}</p>
      )}
      {(run.skippedProfiles ?? 0) > 0 && run.missingIdentityProfiles == null && (
        <p className="v2-enrich-metrics">Motifs non enregistrés pour cette collecte historique.</p>
      )}
    </>
  );
}

export function EnrichmentPage() {
  const [query, setQuery] = useState("");
  const [location, setLocation] = useState("");
  const [currentJobTitle, setCurrentJobTitle] = useState("");
  const [maxProfiles, setMaxProfiles] = useState(25);
  const [profileLimit, setProfileLimit] = useState<number | null>(null);
  const [limitsError, setLimitsError] = useState(false);
  const [limitsRetry, setLimitsRetry] = useState(0);
  const [replayIdInput, setReplayIdInput] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState("");
  const [run, setRun] = useState<EnrichmentRun | null>(null);
  const [history, setHistory] = useState<EnrichmentRun[]>([]);
  const [loadingHistory, setLoadingHistory] = useState(true);
  const [trackingId, setTrackingId] = useState<number | null>(null);
  const [historyError, setHistoryError] = useState(false);

  useEffect(() => {
    let active = true;
    getEnrichmentLimits()
      .then(({ maxProfiles: limit }) => {
        if (!active) return;
        setProfileLimit(limit);
        setMaxProfiles((value) => Math.min(value, limit));
        setLimitsError(false);
      })
      .catch(() => { if (active) setLimitsError(true); });
    return () => { active = false; };
  }, [limitsRetry]);

  const loadHistory = useCallback(() => {
    listEnrichmentRuns()
      .then((items) => {
        setHistory(items);
        setHistoryError(false);
      })
      .catch(() => setHistoryError(true))
      .finally(() => setLoadingHistory(false));
  }, []);

  useEffect(() => {
    loadHistory();
  }, [loadHistory]);

  useEffect(() => {
    if (trackingId === null) return;
    let active = true;
    let timer: ReturnType<typeof setTimeout> | undefined;
    async function poll() {
      try {
        const value = await getEnrichmentRun(trackingId!);
        if (!active) return;
        setRun(value);
        if (value.status === "SUCCEEDED" || value.status === "FAILED") {
          setTrackingId(null);
          setBusy(false);
          loadHistory();
        } else {
          timer = setTimeout(poll, 3500);
        }
      } catch {
        if (!active) return;
        setTrackingId(null);
        setError("Suivi interrompu. La collecte peut être encore en cours. Reprenez son suivi sans lancer une nouvelle collecte.");
      }
    }
    void poll();
    return () => {
      active = false;
      if (timer) clearTimeout(timer);
    };
  }, [trackingId, loadHistory]);

  function resumeTracking(source: EnrichmentRun) {
    setError("");
    setBusy(true);
    setRun(source);
    setTrackingId(source.id);
  }

  function beginTracking(runId: number, seed: Partial<EnrichmentRun>) {
    setTrackingId(runId);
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
    if (busy || !validProfiles || !query.trim()) return;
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
    if (busy || !/^[A-Za-z0-9_-]{4,64}$/.test(clean)) return;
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

  const validProfiles = profileLimit !== null && Number.isInteger(maxProfiles)
    && maxProfiles >= 1 && maxProfiles <= profileLimit;
  const estimatedCost = validProfiles
    ? (Math.ceil(maxProfiles / 25) * 0.1 + maxProfiles * 0.01).toFixed(2)
    : null;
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
              <span>Profils (1 à {profileLimit ?? "…"})</span>
              <input
                type="number"
                min={1}
                max={profileLimit ?? 350}
                step={1}
                required
                value={Number.isFinite(maxProfiles) ? maxProfiles : ""}
                onChange={(event) => setMaxProfiles(event.target.valueAsNumber)}
                disabled={busy || profileLimit === null}
              />
            </label>
          </div>

          {limitsError && (
            <div role="alert">
              Limite de collecte indisponible.
              <Button type="button" variant="secondary" onClick={() => setLimitsRetry((value) => value + 1)}>
                Réessayer
              </Button>
            </div>
          )}
          <p className="v2-enrich-note">
            Coût estimé : <strong>{estimatedCost === null ? "—" : `${estimatedCost} $`}</strong> (0,10 $ / page de 25 résultats + 0,01 $
            / profil, recherche d’e-mail incluse). Seules les coordonnées réelles sont conservées ;
            aucune donnée fictive n’est générée.
          </p>

          <div className="v2-import-footer">
            <ActionLink href="/app/talents" variant="secondary">
              Voir les talents
            </ActionLink>
            <Button type="submit" busy={busy} disabled={busy || !query.trim() || !validProfiles}>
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
            <Button type="submit" variant="secondary" disabled={busy || !/^[A-Za-z0-9_-]{4,64}$/.test(replayIdInput.trim())}>
              <RotateCcw size={14} aria-hidden="true" />
              Réimporter ce dataset
            </Button>
          </form>
        </details>

        {run && isRunning && trackingId !== null && <EnrichmentLiveLoader run={run} />}
        {run && isRunning && trackingId === null && (
          <Button type="button" variant="secondary" onClick={() => resumeTracking(run)}>
            Reprendre le suivi
          </Button>
        )}

        {run && !isRunning && (
          <div className="v2-enrich-active v2-enrich-finished" role="status">
            <div className="v2-import-processing-head">
              <Globe size={18} aria-hidden="true" className="v2-enrich-globe" />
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
        ) : historyError ? (
          <p role="alert">Historique indisponible. Actualisez pour réessayer.</p>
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
                  {(item.status === "QUEUED" || item.status === "RUNNING") && (
                    <button type="button" className="v2-enrich-replay-btn" disabled={busy}
                      onClick={() => resumeTracking(item)}>
                      Suivre
                    </button>
                  )}
                  {item.apifyRunId && (item.status === "SUCCEEDED" || item.status === "FAILED") && (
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
