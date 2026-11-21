import assert from "node:assert/strict";
import { mkdir, writeFile } from "node:fs/promises";
import path from "node:path";
import { pathToFileURL } from "node:url";
const { chromium } = await import(
  process.env.PLAYWRIGHT_MODULE
    ? pathToFileURL(process.env.PLAYWRIGHT_MODULE).href
    : "playwright"
);
const base = process.env.TEST_BASE_URL ?? "http://127.0.0.1:3012";
const browser = await chromium.launch({ channel: "chrome", headless: true });
const context = await browser.newContext({
  viewport: { width: 1440, height: 1000 },
  reducedMotion: "reduce",
});
const page = await context.newPage(),
  errors = [];
page.on("pageerror", (e) => errors.push(e.message));
const out = path.resolve("docs/validation-parcours-final");
await mkdir(out, { recursive: true });
const key = "sirh-talent-search-v1",
  results = [];
const expectedStarts = [
  "2021-06",
  "2021-09",
  "2023-07",
  "2024-03",
  "2024-04",
  "2024-09",
  "2024-09",
  "2025-02",
  "2025-11",
  "2026-06",
];
async function sequence() {
  return page
    .locator(".career-events > li")
    .evaluateAll((items) =>
      items.map((e) => ({ id: e.dataset.eventId, start: e.dataset.start })),
    );
}
async function checkLayout(width) {
  await page.setViewportSize({ width, height: 1000 });
  await page.waitForFunction(() => {
    const svg = document.querySelector(".career-rail");
    return (
      svg &&
      Math.abs(svg.viewBox.baseVal.width - svg.getBoundingClientRect().width) <
        1
    );
  });
  await page.evaluate(
    () =>
      new Promise((resolve) =>
        requestAnimationFrame(() => requestAnimationFrame(resolve)),
      ),
  );
  await page.waitForFunction(() => {
    const route = document.querySelector(".career-route"),
      svg = document.querySelector(".career-rail");
    return (
      route &&
      svg &&
      Math.abs(
        route.getBoundingClientRect().height - svg.viewBox.baseVal.height,
      ) < 1 &&
      [...document.querySelectorAll(".career-events > li")].every(
        (li) =>
          Math.abs(
            parseFloat(getComputedStyle(li).left) - parseFloat(li.style.left),
          ) < 1 &&
          Math.abs(
            parseFloat(getComputedStyle(li).top) - parseFloat(li.style.top),
          ) < 1,
      )
    );
  });
  const layout = await page.evaluate(() => {
    const svg = document.querySelector(".career-rail"),
      curve = svg.querySelector("path"),
      rect = svg.getBoundingClientRect();
    const length = curve.getTotalLength(),
      samples = [];
    for (let d = 0; d < length; d += 1) samples.push(curve.getPointAtLength(d));
    samples.push(curve.getPointAtLength(length));
    const nodes = [...document.querySelectorAll(".career-events > li")].map(
      (li) => {
        const r = li.querySelector(".career-node").getBoundingClientRect(),
          label = li.querySelector(".career-event").getBoundingClientRect();
        const x = r.x + r.width / 2 - rect.x,
          y = r.y + r.height / 2 - rect.y;
        const distance = Math.min(
          ...samples.map((p) => Math.hypot(p.x - x, p.y - y)),
        );
        return {
          pathBehindLabel: samples.some(
            (p) =>
              p.x + rect.x > label.left + 1 &&
              p.x + rect.x < label.right - 1 &&
              p.y + rect.y > label.top + 1 &&
              p.y + rect.y < label.bottom - 1,
          ),
          row: Number(li.dataset.row),
          computedLeft: getComputedStyle(li).left,
          computedVar: getComputedStyle(li).getPropertyValue("--point-x"),
          parentWidth: li.offsetParent.getBoundingClientRect().width,
          liX: li.getBoundingClientRect().x,
          nodeLeft: getComputedStyle(li.querySelector(".career-node")).left,
          svgWidth: rect.width,
          viewBox: svg.getAttribute("viewBox"),
          pointX: li.style.getPropertyValue("--point-x"),
          first: curve.getAttribute("d").slice(0, 150),
          x,
          y,
          distance,
          label: {
            left: label.left,
            right: label.right,
            top: label.top,
            bottom: label.bottom,
          },
        };
      },
    );
    return {
      width: innerWidth,
      scrollWidth: document.documentElement.scrollWidth,
      height: rect.height,
      columns: Number(document.querySelector(".career-route").dataset.columns),
      nodes,
    };
  });
  assert.ok(
    layout.scrollWidth <= width + 1,
    `Overflow ${width}: ${JSON.stringify(layout)}`,
  );
  for (const [i, node] of layout.nodes.entries()) {
    assert.equal(
      node.pathBehindLabel,
      false,
      `Path behind label ${i} at ${width}`,
    );
    assert.ok(
      node.distance < 1.5,
      `Node ${i} is not on the path at ${width}: ${JSON.stringify(node)}`,
    );
    assert.ok(
      node.label.left >= 0 && node.label.right <= width + 1,
      `Bounds at ${width}: ${JSON.stringify(layout)}`,
    );
    if (i && layout.nodes[i - 1].row === node.row)
      assert.ok(
        node.row % 2
          ? node.x < layout.nodes[i - 1].x
          : node.x > layout.nodes[i - 1].x,
      );
    for (const other of layout.nodes.slice(i + 1)) {
      const a = node.label,
        b = other.label;
      assert.ok(
        a.right <= b.left ||
          b.right <= a.left ||
          a.bottom <= b.top ||
          b.bottom <= a.top,
        "Overlapping labels",
      );
    }
  }
  return layout;
}
const captureStyle =
  ".topbar,.skip-link { opacity:0 !important; visibility:hidden !important; }";
try {
  await page.goto(`${base}/connexion`);
  await page
    .getByRole("button", {
      name: "Ouvrir la session Conseiller de démonstration",
    })
    .click();
  await page.waitForURL(`${base}/app`);
  await page.goto(`${base}/app/importer-cv`);
  await page
    .getByLabel("Choisir un CV PDF")
    .setInputFiles(path.resolve("tests/fixtures/cv-reference-ten-events.pdf"));
  await page
    .getByRole("button", { name: "Analyser le CV", exact: true })
    .click();
  await page
    .getByRole("heading", { name: "Parcours extrait du CV", exact: true })
    .waitFor();
  assert.equal(await page.locator(".career-node").count(), 10);
  assert.equal(await page.locator(".career-event").count(), 10);
  assert.equal(
    await page.locator(".analysis-technical").getAttribute("open"),
    null,
  );
  assert.equal(
    await page.locator(".import-fieldset").getByRole("textbox").count(),
    0,
  );
  const initial = await sequence();
  assert.deepEqual(
    initial.map((e) => e.start),
    expectedStarts,
  );
  await page
    .getByRole("button", {
      name: "Étape 10 : Stagiaire DevOps et automatisation",
      exact: true,
    })
    .click();
  const detail = page.getByRole("region", {
    name: "Détails de l’étape sélectionnée",
  });
  assert.match(await detail.textContent(), /juin 2026.*août 2026/s);
  assert.match(await detail.textContent(), /déploiements Kubernetes/);
  for (const width of [1440, 768, 390]) {
    results.push(await checkLayout(width));
    assert.deepEqual(await sequence(), initial);
    await page.locator(".career-path").screenshot({
      path: path.join(out, `parcours-${width}.png`),
      style: captureStyle,
    });
  }
  await page
    .getByRole("link", { name: "Revenir à la Base de talents", exact: true })
    .getAttribute("href")
    .then((h) => assert.equal(h, "/app/talents"));
  await page
    .getByRole("button", { name: "Enregistrer le profil", exact: true })
    .click();
  await page
    .getByRole("heading", { name: "Le profil a été enregistré" })
    .waitFor();
  const href = await page
    .getByRole("link", { name: /Consulter le profil/ })
    .getAttribute("href");
  const stored = await page.evaluate(
      (k) => JSON.parse(localStorage.getItem(k)),
      key,
    ),
    candidate = stored.candidates.at(-1),
    count = stored.candidates.length;
  await page.goto(`${base}${href}`);
  await page
    .getByRole("tab", { name: "Parcours professionnel", exact: true })
    .click();
  assert.deepEqual(await sequence(), initial);
  await page.reload();
  await page
    .getByRole("tab", { name: "Parcours professionnel", exact: true })
    .click();
  assert.deepEqual(await sequence(), initial);
  await page.getByRole("link", { name: "Réanalyser le CV" }).click();
  await page.getByTitle("Aperçu du CV PDF importé").waitFor();
  await page
    .getByRole("button", { name: "Analyser le CV", exact: true })
    .click();
  await page
    .getByRole("heading", { name: "Parcours extrait du CV", exact: true })
    .waitFor();
  assert.deepEqual(
    (await sequence()).map((e) => e.start),
    expectedStarts,
  );
  await page
    .getByRole("button", { name: "Mettre à jour ce profil", exact: true })
    .click();
  await page
    .getByRole("heading", { name: "Le profil a été enregistré" })
    .waitFor();
  const again = await page.evaluate(
    (k) => JSON.parse(localStorage.getItem(k)),
    key,
  );
  assert.equal(again.candidates.length, count);
  assert.equal(again.candidates.at(-1).id, candidate.id);
  // Render-only cases deliberately shuffled in isolated browser storage.
  for (const n of [1, 3, 5, 10, 15]) {
    const events = Array.from({ length: n }, (_, i) => ({
      ...candidate.careerEvents[i % 10],
      id: `render-${i}`,
      title: `Étape de test ${i + 1}`,
      start: String(2010 + i),
      end: "",
      ongoing: false,
    })).reverse();
    await page.evaluate(
      ({ key, id, events }) => {
        const s = JSON.parse(localStorage.getItem(key));
        s.candidates.find((c) => c.id === id).careerEvents = events;
        localStorage.setItem(key, JSON.stringify(s));
      },
      { key, id: candidate.id, events },
    );
    await page.goto(`${base}${href}`);
    await page
      .getByRole("tab", { name: "Parcours professionnel", exact: true })
      .click();
    assert.equal(await page.locator(".career-node").count(), n);
    assert.deepEqual(
      (await sequence()).map((e) => e.id),
      events.toReversed().map((e) => e.id),
    );
    for (const width of [1440, 390]) await checkLayout(width);
    const node = page.locator(".career-node").first();
    await node.focus();
    await page.keyboard.press("Enter");
    assert.match(await detail.textContent(), /Étape de test 1/);
    await page.keyboard.press("End");
    assert.equal(
      await page.locator(".career-node").last().getAttribute("aria-pressed"),
      "true",
    );
    assert.match(await detail.textContent(), new RegExp(`Étape de test ${n}`));
    await page.locator(".career-path").screenshot({
      path: path.join(out, `parcours-${n}-etapes.png`),
      style: captureStyle,
    });
  }
  assert.deepEqual(errors, []);
  await writeFile(
    path.join(out, "chrome-results.json"),
    JSON.stringify(
      {
        browser: browser.version(),
        realPDF: true,
        events: 10,
        chronologyAfterReload: true,
        reanalysisSameId: true,
        counts: [1, 3, 5, 10, 15],
        responsive: results,
        errors,
      },
      null,
      2,
    ),
  );
  console.log(
    "PASS Chrome : 10 événements réels, ordre persistant, réanalyse, points sur le tracé, étiquettes sans chevauchement, clavier et responsive.",
  );
} catch (error) {
  await page.screenshot({
    path: path.join(out, "failure.png"),
    fullPage: true,
  });
  throw error;
} finally {
  await context.close();
  await browser.close();
}
