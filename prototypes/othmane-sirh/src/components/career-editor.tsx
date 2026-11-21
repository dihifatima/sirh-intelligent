"use client";
import { Plus, Trash2 } from "lucide-react";
import type { CareerEvent, CareerEventKind } from "@/lib/types";
import { parseSkills } from "@/lib/utils";
import { careerKinds, newCareerEvent } from "@/services/career";
import { Button, Field } from "./ui";

export function CareerEditor({
  events,
  onChange,
}: {
  events: CareerEvent[];
  onChange: (events: CareerEvent[]) => void;
}) {
  function change(id: string, fields: Partial<CareerEvent>) {
    onChange(events.map((e) => (e.id === id ? { ...e, ...fields } : e)));
  }
  const labels = {
    education: [
      "Diplôme",
      "Établissement",
      "Description courte",
      "Compétences",
    ],
    employment: [
      "Poste",
      "Entreprise",
      "Description",
      "Compétences mobilisées",
    ],
    internship: [
      "Intitulé du stage",
      "Organisation",
      "Missions principales",
      "Compétences acquises",
    ],
    certification: [
      "Nom de la certification",
      "Organisme",
      "Description courte",
      "Compétences associées",
    ],
    project: [
      "Nom du projet",
      "Organisation (facultatif)",
      "Description courte",
      "Technologies utilisées",
    ],
  };
  return (
    <div className="career-editor">
      <p className="muted small">
        Dates facultatives : AAAA, AAAA-MM ou AAAA-MM-JJ. Conservez uniquement
        la précision connue. Modifier les dates réorganise automatiquement le
        parcours.
      </p>
      {(Object.keys(careerKinds) as CareerEventKind[]).map((kind) => (
        <section
          className="career-editor-group"
          key={kind}
          aria-label={careerKinds[kind]}
        >
          <div className="flex-between">
            <h3>{careerKinds[kind]}</h3>
            <Button
              variant="secondary"
              onClick={() => onChange([...events, newCareerEvent(kind)])}
            >
              <Plus size={15} />
              Ajouter : {careerKinds[kind]}
            </Button>
          </div>
          {!events.some((e) => e.kind === kind) && (
            <p className="muted small">Aucune entrée renseignée.</p>
          )}
          {events
            .filter((e) => e.kind === kind)
            .map((e, i) => (
              <fieldset className="career-editor-entry" key={e.id}>
                <legend>
                  {careerKinds[kind]} {i + 1}
                </legend>
                <div className="form-grid">
                  <Field label={labels[kind][0]}>
                    <input
                      value={e.title}
                      onChange={(v) => change(e.id, { title: v.target.value })}
                    />
                  </Field>
                  <Field label={`${labels[kind][1]}`}>
                    <input
                      value={e.organization}
                      onChange={(v) =>
                        change(e.id, { organization: v.target.value })
                      }
                    />
                  </Field>
                  <Field
                    label={
                      kind === "certification"
                        ? "Date de certification"
                        : "Date de début"
                    }
                    hint="Ex. 2021, 2021-09 ou 2021-09-15"
                  >
                    <input
                      value={e.start}
                      placeholder="Non renseignée"
                      onChange={(v) =>
                        change(e.id, { start: v.target.value.trim() })
                      }
                    />
                  </Field>
                  {kind !== "certification" && (
                    <Field
                      label="Date de fin"
                      hint={
                        e.ongoing
                          ? "Étape en cours"
                          : "Laisser vide si inconnue"
                      }
                    >
                      <input
                        disabled={e.ongoing}
                        value={e.end}
                        placeholder="Non renseignée"
                        onChange={(v) =>
                          change(e.id, { end: v.target.value.trim() })
                        }
                      />
                    </Field>
                  )}
                  {kind !== "certification" && (
                    <label className="check-label span-2">
                      <input
                        type="checkbox"
                        checked={e.ongoing}
                        onChange={(v) =>
                          change(e.id, {
                            ongoing: v.target.checked,
                            end: v.target.checked ? "" : e.end,
                          })
                        }
                      />
                      Étape en cours
                    </label>
                  )}
                  <Field className="span-2" label={labels[kind][2]}>
                    <textarea
                      rows={3}
                      value={e.description}
                      onChange={(v) =>
                        change(e.id, { description: v.target.value })
                      }
                    />
                  </Field>
                  <Field
                    className="span-2"
                    label={labels[kind][3]}
                    hint="Séparez les compétences par des virgules."
                  >
                    <input
                      defaultValue={e.skills.join(", ")}
                      onChange={(v) =>
                        change(e.id, { skills: parseSkills(v.target.value) })
                      }
                    />
                  </Field>
                </div>
                <Button
                  variant="ghost"
                  onClick={() =>
                    onChange(events.filter((item) => item.id !== e.id))
                  }
                >
                  <Trash2 size={15} />
                  Supprimer cette étape
                </Button>
              </fieldset>
            ))}
        </section>
      ))}
    </div>
  );
}
