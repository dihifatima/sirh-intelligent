"use client";
import { useEffect, useRef, useState, useId, type KeyboardEvent } from "react";
import { ArrowLeft, ArrowRight } from "lucide-react";
import type { CareerEvent } from "@/lib/types";
import {
  careerKinds,
  eventPeriod,
  type orderCareerEvents,
} from "@/services/career";
import { careerLayout } from "@/services/career-layout";
import { skillGroups } from "@/services/skill-groups";
import { Badge, Button, Empty } from "./ui";

type Timeline = ReturnType<typeof orderCareerEvents>;
/** Receives an ordered model. Screen position never changes chronological order. */
export function CareerJourney({ timeline }: { timeline: Timeline }) {
  const { dated, undated } = timeline;
  const all = [...dated.map((row) => row.event), ...undated];
  const [selected, setSelected] = useState<string | null>(null);
  const [width, setWidth] = useState(800);
  const container = useRef<HTMLDivElement>(null);
  const nodes = useRef<(HTMLButtonElement | null)[]>([]);
  const detailId = useId();
  useEffect(() => {
    const element = container.current;
    if (!element) return;
    const measure = () => {
      const w = element.getBoundingClientRect().width;
      if (w > 0) setWidth(w);
    };
    measure();
    if (typeof ResizeObserver === "undefined") return;
    const observer = new ResizeObserver(measure);
    observer.observe(element);
    return () => observer.disconnect();
  }, [dated.length]);
  const layout = careerLayout(dated.length, width);
  const index = all.findIndex((e) => e.id === selected);
  const active = all[index];
  const activeRow = dated.find((row) => row.event.id === selected);
  function select(event: CareerEvent) {
    setSelected(event.id);
  }
  function keyNavigation(e: KeyboardEvent<HTMLButtonElement>, i: number) {
    let next = i;
    if (e.key === "ArrowRight" || e.key === "ArrowDown")
      next = Math.min(dated.length - 1, i + 1);
    else if (e.key === "ArrowLeft" || e.key === "ArrowUp")
      next = Math.max(0, i - 1);
    else if (e.key === "Home") next = 0;
    else if (e.key === "End") next = dated.length - 1;
    else return;
    e.preventDefault();
    nodes.current[next]?.focus();
    select(dated[next].event);
  }
  function label(event: CareerEvent, number?: number, width?: number) {
    return (
      <button
        type="button"
        style={width === undefined ? undefined : { width }}
        className={`career-event career-${event.kind} ${selected === event.id ? "is-selected" : ""}`}
        aria-label={`Voir ${event.title || careerKinds[event.kind]} : ${eventPeriod(event)}`}
        aria-controls={detailId}
        aria-pressed={selected === event.id}
        onClick={() => select(event)}
      >
        <span className="career-period">
          {number !== undefined && <b>{number}. </b>}
          {eventPeriod(event)}
        </span>
        <span className="career-category">
          <i aria-hidden="true" />
          {careerKinds[event.kind]}
        </span>
        <strong>{event.title || "Intitulé à compléter"}</strong>
        {event.organization && (
          <span className="career-organization">{event.organization}</span>
        )}
        {event.description && (
          <span className="career-description">
            {event.description.split(/\r?\n/)[0]}
          </span>
        )}
      </button>
    );
  }
  return (
    <div className={`career-path ${dated.length ? "has-dated" : ""}`}>
      {!all.length ? (
        <Empty
          title="Un parcours à compléter"
          description="Aucune étape structurée n’est renseignée. Les formations et expériences historiques restent disponibles dans la fiche."
        />
      ) : (
        <>
          <div className="career-intro">
            <h3>Parcours académique et professionnel</h3>
            <p className="muted small">
              Du plus ancien au plus récent. Suivez les numéros et les flèches,
              de gauche à droite puis en sens inverse. Les distances ne
              représentent pas les durées.
            </p>
          </div>
          <div className="career-legend" aria-label="Résumé du parcours">
            {Object.entries(careerKinds).map(([kind, label]) => (
              <span className={`career-${kind}`} key={kind}>
                <i aria-hidden="true" />
                {label} · {all.filter((e) => e.kind === kind).length}
              </span>
            ))}
          </div>
          {!!dated.length && (
            <div
              className="career-route"
              ref={container}
              data-testid="career-route"
              data-columns={layout.columns}
              style={{ height: layout.height }}
            >
              <svg
                className="career-rail"
                viewBox={`0 0 ${layout.width} ${layout.height}`}
                preserveAspectRatio="none"
                aria-hidden="true"
              >
                <path
                  d={layout.path}
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="2.5"
                  vectorEffect="non-scaling-stroke"
                />
                {layout.arrows.map((a, i) => (
                  <path
                    key={i}
                    d="M -4 -4 L 1 0 L -4 4"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="1.8"
                    transform={`translate(${a.x} ${a.y}) rotate(${a.angle})`}
                  />
                ))}
              </svg>
              <ol
                className="career-events"
                aria-label="Étapes par date de début"
              >
                {dated.map(({ event }, i) => {
                  const point = layout.points[i];
                  return (
                    <li
                      key={event.id}
                      data-event-id={event.id}
                      data-start={event.start}
                      data-order={i}
                      data-row={point.row}
                      style={{ left: point.x, top: point.y }}
                    >
                      <button
                        type="button"
                        ref={(el) => {
                          nodes.current[i] = el;
                        }}
                        className={`career-node ${selected === event.id ? "is-selected" : ""}`}
                        aria-label={`Étape ${i + 1} : ${event.title}`}
                        aria-controls={detailId}
                        aria-pressed={selected === event.id}
                        onClick={() => select(event)}
                        onKeyDown={(e) => keyNavigation(e, i)}
                      >
                        <span />
                      </button>
                      {label(event, i + 1, point.labelWidth)}
                    </li>
                  );
                })}
              </ol>
            </div>
          )}
          <section
            className={`career-detail-panel ${active ? `career-${active.kind}` : ""}`}
            id={detailId}
            aria-label="Détails de l’étape sélectionnée"
          >
            <h3>Détails de l’étape sélectionnée</h3>
            {!active ? (
              <p className="muted small">
                Sélectionnez un point ou une étiquette pour consulter les
                missions, les compétences et le passage du CV. Au clavier : Tab
                puis Entrée ; les flèches suivent l’ordre chronologique.
              </p>
            ) : (
              <>
                <div className="career-detail" aria-live="polite">
                  <div className="career-detail-kicker"><Badge tone="blue">{careerKinds[active.kind]}</Badge><span>Étape {index + 1} / {all.length}</span></div>
                  <h4>{active.title || "Détail de l’étape"}</h4>
                  <div className="career-detail-meta">
                    {active.organization && <p><span>Entreprise ou établissement</span><strong>{active.organization}</strong></p>}
                    <p><span>Période</span><strong>{eventPeriod(active)}</strong></p>
                  </div>
                  {(activeRow?.uncertain ||
                    activeRow?.overlaps ||
                    !!active.warnings?.length) && (
                    <div className="career-cautions">
                      {activeRow?.uncertain && (
                        <p>
                          Dates de début égales ou partiellement connues : ordre
                          relatif incertain, ordre source conservé en cas
                          d’égalité.
                        </p>
                      )}
                      {activeRow?.overlaps && (
                        <p>
                          Périodes simultanées possibles avec une autre étape.
                        </p>
                      )}
                      {!!active.warnings?.length && (
                        <ul>
                          {active.warnings.map((w) => (
                            <li key={w}>{w}</li>
                          ))}
                        </ul>
                      )}
                    </div>
                  )}
                  <p className="career-full-description">
                    {active.description || "Description non renseignée"}
                  </p>
                  {skillGroups(active.skills).map(([label, skills]) => (
                    <section key={label}>
                      <h5>{label}</h5>
                      <div className="skill-list">
                        {skills.map((s) => (
                          <Badge key={s}>{s}</Badge>
                        ))}
                      </div>
                    </section>
                  ))}
                  {active.evidence && (
                    <details>
                      <summary>
                        Texte source du PDF · page {active.evidence.page}{active.evidence.block === undefined ? "" : ` · bloc ${active.evidence.block}`}
                      </summary>
                      <pre className="extracted-text">
                        {active.evidence.text}
                      </pre>
                    </details>
                  )}
                </div>
                <div className="career-detail-actions">
                  <Button
                    variant="secondary"
                    disabled={index <= 0}
                    onClick={() => select(all[index - 1])}
                  >
                    <ArrowLeft size={16} />
                    Étape précédente
                  </Button>
                  <Button
                    variant="secondary"
                    disabled={index === all.length - 1}
                    onClick={() => select(all[index + 1])}
                  >
                    Étape suivante
                    <ArrowRight size={16} />
                  </Button>
                  <Button
                    variant="ghost"
                    onClick={() => {
                      setSelected(null);
                      nodes.current[index]?.focus();
                    }}
                  >
                    Fermer les détails
                  </Button>
                </div>
              </>
            )}
          </section>
          {!!undated.length && (
            <section className="career-undated">
              <h3>Dates à préciser</h3>
              <p className="muted small">
                Ces étapes restent accessibles sans leur attribuer une date ou
                un ordre chronologique.
              </p>
              <ul>
                {undated.map((event) => (
                  <li key={event.id}>{label(event)}</li>
                ))}
              </ul>
            </section>
          )}
        </>
      )}
    </div>
  );
}
