import assert from "node:assert/strict";
import { test } from "node:test";
import { readFileSync } from "node:fs";
import { toCareerEvents, type CandidateEvent, type CandidateEventType, type CandidateProfile } from "../src/services/candidates-api";
import { orderCareerEvents } from "../src/services/career";

test("profil fictif Salma : 13 événements, dates partielles et preuves conservés", () => {
  const saved = JSON.parse(readFileSync("ai-service/tests/extract_pdf_salma_hybrid_real.json", "utf8")).response;
  const categories: [string, CandidateEventType][] = [
    ["education", "EDUCATION"], ["internships", "INTERNSHIP"], ["experience", "EXPERIENCE"],
    ["projects", "PROJECT"], ["certifications", "CERTIFICATION"],
  ];
  const events: CandidateEvent[] = categories.flatMap(([key, type]) =>
    saved.extraction[key].map((entry: Record<string, string | null>, index: number) => ({
      type, title: entry.title!, organization: entry.organization, startDate: entry.start_date,
      endDate: entry.end_date, description: entry.description,
      evidence: saved.event_sources[key][index].evidence,
      sourcePage: saved.event_sources[key][index].page, sourceBlock: saved.event_sources[key][index].block,
    })));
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
