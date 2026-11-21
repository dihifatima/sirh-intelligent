import assert from "node:assert/strict";
import { test } from "node:test";
import { emptyFilters } from "../src/services/matching";
import { toMatchRequest } from "../src/features/search-api";

test("la question libre ne crée aucun critère structuré", () => {
  assert.deepEqual(toMatchRequest(" Java et 5 ans à Rabat ", { ...emptyFilters }), {
    query: "Java et 5 ans à Rabat", requiredSkills: [], preferredSkills: [], preferredCity: undefined,
    minExperienceMonths: undefined, page: 0, size: 20,
  });
});
test("seuls les filtres explicites sont transmis, avec pagination", () => {
  assert.deepEqual(toMatchRequest("backend", { ...emptyFilters, skill: "Rust", city: "Rabat", minYears: 2 }, 3), {
    query: "backend", requiredSkills: ["Rust"], preferredSkills: [], preferredCity: "Rabat",
    minExperienceMonths: 24, page: 3, size: 20,
  });
});
test("Fès est transmise comme filtre explicite ; toutes les villes n'envoie aucune ville", () => {
  const fes = toMatchRequest("Développeur Java", { ...emptyFilters, city: "Fès", skill: "Java", minYears: 1 });
  assert.equal(fes.preferredCity, "Fès");
  assert.deepEqual(fes.requiredSkills, ["Java"]);
  assert.equal(fes.minExperienceMonths, 12);
  assert.equal(toMatchRequest("Développeur Java", { ...emptyFilters }).preferredCity, undefined);
});
