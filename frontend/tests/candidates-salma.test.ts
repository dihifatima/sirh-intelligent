import assert from "node:assert/strict";
import { test } from "node:test";
import { toCareerEvents, type CandidateEvent, type CandidateEventType, type CandidateProfile } from "../src/services/candidates-api";
import { orderCareerEvents } from "../src/services/career";

test("profil synthétique : 13 événements, dates partielles et preuves conservés", () => {
  // Synthetic substitute: historical JSON is not distributed with this repository.
  const entries: [CandidateEventType, string, string | null, string | null, string | null][] = [
    ["EDUCATION", "Bac sciences", "Lycée Atlas", "2019", null],
    ["EDUCATION", "Licence informatique", "Université Atlas", "2019-09", "2022-06"],
    ["EDUCATION", "Master DATA", "Université Delta", "2022-09", "2024-06"],
    ["INTERNSHIP", "Stage observation", "Studio Delta", "2021-07", "2021-08"],
    ["INTERNSHIP", "Stage développement", "Studio Azur", "2023-02", "2023-06"],
    ["INTERNSHIP", "Stage technique", "Laboratoire Alpha", null, null],
    ["EXPERIENCE", "Analyste de données", "Société Atlas", "2024-07", "2025-10"],
    ["EXPERIENCE", "Développeuse", "Société Delta", "2025-11", null],
    ["PROJECT", "Portail de formation", null, "2022", null],
    ["PROJECT", "Application transport", "Université Atlas", "2023-01", "2023-06"],
    ["PROJECT", "Prototype indépendant", null, null, null],
    ["CERTIFICATION", "Cloud Fundamentals", "Institut Azur", "2024-04", null],
    ["CERTIFICATION", "SQL Advanced", null, "2025-02-07", null],
  ];
  const events: CandidateEvent[] = entries.map(([type, title, organization, startDate, endDate], index) => ({
    type, title, organization, startDate, endDate,
    description: index % 3 === 0 ? null : "Activité synthétique " + (index + 1),
    evidence: [title, organization, startDate, endDate].filter(Boolean).join(" | "),
    sourcePage: index < 7 ? 1 : 2, sourceBlock: index + 1,
  }));
  const profile: CandidateProfile = { id: 17, name: "Profil synthétique", email: null, phone: null, city: null,
    identitySources: [], skills: [], events };
  const adapted = toCareerEvents(profile);
  const timeline = orderCareerEvents(adapted);
  assert.equal(adapted.length, 13);
  assert.equal(timeline.dated.length + timeline.undated.length, 13);
  assert.equal(new Set(adapted.map((event) => event.id)).size, 13);
  for (let i = 0; i < 13; i++) {
    assert.equal(adapted[i].start, events[i].startDate ?? "");
    assert.equal(adapted[i].end, events[i].endDate ?? "");
    assert.equal(adapted[i].description, events[i].description ?? "");
    assert.equal(adapted[i].evidence?.text, events[i].evidence);
    assert.equal(adapted[i].evidence?.page, events[i].sourcePage);
    assert.equal(adapted[i].evidence?.block, events[i].sourceBlock);
  }
});
