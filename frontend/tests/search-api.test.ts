import assert from "node:assert/strict";
import { test } from "node:test";
import { emptyFilters } from "../src/services/matching";
import { initialSearchText, toVerifiedRequest } from "../src/features/search-api";

test("verified search sends only the explicit question and pagination", () => {
  assert.deepEqual(toVerifiedRequest(" web developer ", 2), {
    query: "web developer", page: 2, size: 20,
  });
});

test("incoming filters become visible question text rather than silently ignored fields", () => {
  const text = initialSearchText("Développeur", {
    ...emptyFilters, city: "Rabat", skill: "Java", minYears: 2,
  });
  assert.match(text, /Développeur/);
  assert.match(text, /Compétence obligatoire : Java/);
  assert.match(text, /Réside à Rabat/);
  assert.match(text, /Au moins 2 ans d'expérience professionnelle/);
});
