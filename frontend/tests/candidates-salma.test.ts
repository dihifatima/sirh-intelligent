import assert from "node:assert/strict";
import { test } from "node:test";
import { toCareerEvents, type CandidateEvent, type CandidateEventType, type CandidateProfile } from "../src/services/candidates-api";
import { orderCareerEvents } from "../src/services/career";

test("profil fictif Salma : 13 événements, dates partielles et preuves conservés", () => {
  const sourceEvents: [CandidateEventType, string, string | null, string | null][] = [
    ["EDUCATION", "Baccalauréat scientifique", "2017-06", null],
    ["EDUCATION", "Licence Informatique", "2017-09", "2020-06"],
    ["EDUCATION", "Master Systèmes d’information", "2020", "2022"],
    ["INTERNSHIP", "Stage développement", "2019-07", "2019-08"],
    ["INTERNSHIP", "Stage Data", "2020-03", "2020-06"],
    ["INTERNSHIP", "Stage de fin d’études", "2022-01-15", "2022-06-30"],
    ["EXPERIENCE", "Analyste SI", "2022-07", "2024-04"],
    ["EXPERIENCE", "Développeuse backend", "2024-04", null],
    ["PROJECT", "Portail RH", "2023", "2024"],
    ["PROJECT", "Import CV", "2024-04", "2024-04"],
    ["PROJECT", "Audit de données", null, null],
    ["CERTIFICATION", "Certification SQL", "2021", null],
    ["CERTIFICATION", "Certification Cloud", "2023-05", null],
  ];
  const events: CandidateEvent[] = sourceEvents.map(([type, title, startDate, endDate], index) => ({
    type, title, startDate, endDate, organization: "Organisation fictive",
    description: index % 2 ? `Activité de test ${index + 1}` : null,
    evidence: `${title} · ${startDate ?? "date non indiquée"}`,
    sourcePage: index < 7 ? 1 : 2, sourceBlock: index + 1,
  }));
  const profile: CandidateProfile = { id: 17, name: "Salma El Fassi", email: null, phone: null, city: null,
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
