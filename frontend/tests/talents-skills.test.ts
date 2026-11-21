import { test } from "node:test";
import assert from "node:assert/strict";
import { uniqueDisplaySkills } from "../src/features/talents";

test("compétences affichées sans doublons de casse ou d'espaces", () => {
  assert.deepEqual(
    uniqueDisplaySkills(["FastAPI", " fastapi ", "Spring  Boot", "spring boot", "SQL"]),
    ["FastAPI", "Spring  Boot", "SQL"],
  );
});
