import { test } from "node:test";
import assert from "node:assert/strict";
import { createSeed } from "../src/lib/seed";
import {
  MATCHING_VERSION,
  parseQuery,
  scoreCandidate,
} from "../src/services/matching";
import { simulateExtraction } from "../src/services/mock";
import {
  mainCandidate,
  updateCandidateProfile,
} from "../src/services/profiles";
import { restoreState } from "../src/services/storage";
import { inPeriod } from "../src/services/statistics";
import { readFileSync } from "node:fs";

test("V2 : le DevOps reste à 100, dont 80 évalués et 20 neutres", () => {
  const candidate = {
    ...mainCandidate(createSeed()),
    title: "DevOps",
    skills: ["Docker", "Kubernetes", "AWS"],
    years: 6,
  };
  const result = scoreCandidate(
    candidate,
    parseQuery("Docker Kubernetes AWS, quatre ans minimum"),
  );
  assert.equal(MATCHING_VERSION, "demo-rules-1.0");
  assert.equal(result.score, 100);
  assert.equal(
    result.breakdown
      .filter((part) => part.evaluated)
      .reduce((sum, part) => sum + part.points, 0),
    80,
  );
  assert.deepEqual(
    result.breakdown
      .filter((part) => !part.evaluated)
      .map((part) => part.label),
    ["Localisation", "Disponibilité"],
  );
  const skillOnly = scoreCandidate(candidate, parseQuery("Docker"));
  assert.equal(skillOnly.score, 100);
  assert.equal(skillOnly.breakdown.filter((part) => part.evaluated).length, 1);
  const textOnly = scoreCandidate(candidate, parseQuery(candidate.name));
  assert.ok(textOnly.breakdown.every((part) => !part.evaluated));
  assert.equal(textOnly.score, 100);
});

test("V2 : préparer le formulaire CV préserve toutes les corrections sans muter le profil", () => {
  const profile = {
    ...mainCandidate(createSeed()),
    name: "Profil corrigé",
    title: "Data analyst",
    years: 8,
    city: "Rabat",
    skills: ["SQL", "Python"],
  };
  const draft = simulateExtraction(profile);
  assert.deepEqual(draft, profile);
  draft.skills.push("Excel");
  assert.deepEqual(profile.skills, ["SQL", "Python"]);
});

test("V2 : profil principal identifié par ID et compte lié synchronisés après rechargement", () => {
  const seed = createSeed();
  seed.candidates.reverse();
  const original = mainCandidate(seed);
  const changed = {
    ...original,
    name: "Nouvelle identité",
    title: "Architecte Cloud",
    skills: ["AWS"],
    city: "Tanger",
    years: 9,
    email: "cloud@example.com",
  };
  const next = updateCandidateProfile(seed, changed);
  const restored = restoreState(JSON.stringify(next)).data;
  assert.deepEqual(mainCandidate(restored), changed);
  assert.equal(
    restored.users.find((user) => user.candidateId === changed.id)?.name,
    changed.name,
  );
  assert.equal(
    restored.users.find((user) => user.candidateId === changed.id)?.email,
    changed.email,
  );
  assert.equal(restored.candidates.length, seed.candidates.length);
});

test("V2 : une sauvegarde V1 garde les données et reçoit le lien explicite du compte historique", () => {
  const seed = createSeed();
  delete seed.users[1].candidateId;
  seed.candidates[0].name = "Nom personnalisé V1";
  const migrated = restoreState(JSON.stringify(seed));
  assert.equal(migrated.error, null);
  assert.deepEqual(migrated.data.candidates, seed.candidates);
  assert.deepEqual(migrated.data.jobs, seed.jobs);
  assert.equal(migrated.data.users[1].candidateId, "talent-1");
  assert.equal(migrated.data.users[1].name, "Nom personnalisé V1");
  seed.users[1].candidateId = null;
  assert.equal(
    restoreState(JSON.stringify(seed)).data.users[1].candidateId,
    null,
  );
});

test("V2 : statistiques bornées, sans dates futures ni dates invalides", () => {
  const asOf = Date.parse("2026-10-23T12:00:00Z");
  assert.equal(inPeriod("2026-10-23T12:00:00Z", 7, asOf), true);
  assert.equal(inPeriod("2026-10-16T12:00:00Z", 7, asOf), true);
  assert.equal(inPeriod("2026-10-16T11:59:59Z", 7, asOf), false);
  assert.equal(inPeriod("2026-10-24T12:00:00Z", 7, asOf), false);
  assert.equal(inPeriod("invalide", 7, asOf), false);
});

function luminance(hex: string) {
  const channels = [1, 3, 5]
    .map((index) => parseInt(hex.slice(index, index + 2), 16) / 255)
    .map((value) =>
      value <= 0.04045 ? value / 12.92 : ((value + 0.055) / 1.055) ** 2.4,
    );
  return channels[0] * 0.2126 + channels[1] * 0.7152 + channels[2] * 0.0722;
}
test("V2 : contraste des textes secondaires et badges partagés au moins 4,5:1", () => {
  const css = readFileSync("src/styles/base.css", "utf8");
  const muted = css.match(/--muted:\s*(#[\da-f]{6})/)![1];
  const pairs = [
    [muted, "#ffffff"],
    [muted, "#f5f7fb"],
    [muted, "#e8f8f5"],
    ["#ffffff", "#2868ea"],
  ];
  for (const selector of [
    "badge",
    "badge-blue",
    "badge-green",
    "badge-teal",
    "badge-amber",
    "badge-red",
    "badge-violet",
    "score",
    "score-mid",
    "score-low",
  ]) {
    const rule = css.match(new RegExp(`\\.${selector} \\{([^}]+)`))![1];
    const foreground = rule.match(
      /(?<![-\w])color:\s*(#[\da-f]{6}|var\(--muted\))/,
    )![1];
    const background = rule.match(/background:\s*(#[\da-f]{6})/)![1];
    pairs.push([foreground.startsWith("var") ? muted : foreground, background]);
  }
  for (const [foreground, background] of pairs) {
    const a = luminance(foreground),
      b = luminance(background);
    const ratio = (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
    assert.ok(
      ratio >= 4.5,
      `${foreground} sur ${background} : ${ratio.toFixed(2)}:1`,
    );
  }
});
