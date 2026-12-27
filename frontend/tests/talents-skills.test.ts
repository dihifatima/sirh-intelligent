import { test } from "node:test";
import assert from "node:assert/strict";
import { uniqueDisplaySkills } from "../src/features/talents";
import { displaySkills } from "../src/features/talents-api";

test("compétences affichées sans doublons de casse ou d'espaces", () => {
  assert.deepEqual(
    uniqueDisplaySkills(["FastAPI", " fastapi ", "Spring  Boot", "spring boot", "SQL"]),
    ["FastAPI", "Spring  Boot", "SQL"],
  );
});

test("l’annuaire API masque les fragments historiques sans masquer les technologies", () => {
  const skills = ["2024", "3.11", "v3.11", ".", "Python 3.11", "C++", ".NET", "PL/SQL", "OutilRare"];
  assert.deepEqual(displaySkills({
    id: 1, name: null, email: null, phone: null, city: null, identitySources: [], events: [],
    skills: skills.map(name => ({ name, evidence: name, sourcePage: 1, sourceBlock: 1 })),
  }), ["Python 3.11", "C++", ".NET", "PL/SQL", "OutilRare"]);
});
