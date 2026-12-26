import assert from "node:assert/strict";
import { test } from "node:test";
import { emptyFilters } from "../src/services/matching";
import {
  initialSearchText,
  toSearchV2Request,
  toVerifiedRequest,
} from "../src/features/search-api";

test("verified V2 search sends explicit query and pagination by default", () => {
  assert.deepEqual(toVerifiedRequest(" web developer ", 2), {
    query: "web developer",
    page: 2,
    size: 20,
  });
});

test("toSearchV2Request includes optional V2 verification parameters only when provided", () => {
  assert.deepEqual(
    toSearchV2Request("  Développeur Java  ", {
      page: 0,
      size: 20,
      asOf: "2026-12-26",
      maxCandidatesToVerify: 15,
      maxPaidModelCalls: 5,
    }),
    {
      query: "Développeur Java",
      page: 0,
      size: 20,
      asOf: "2026-12-26",
      maxCandidatesToVerify: 15,
      maxPaidModelCalls: 5,
    },
  );
});

test("incoming filters become visible question text rather than silently ignored fields", () => {
  const text = initialSearchText("Développeur", {
    ...emptyFilters,
    city: "Rabat",
    skill: "Java",
    minYears: 2,
  });
  assert.match(text, /Développeur/);
  assert.match(text, /Compétence obligatoire : Java/);
  assert.match(text, /Réside à Rabat/);
  assert.match(text, /Au moins 2 ans d'expérience professionnelle/);
});
