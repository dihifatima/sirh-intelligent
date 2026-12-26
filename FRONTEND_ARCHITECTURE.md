# SIRH Intelligent — Frontend Architecture & UI/UX Guide (`frontend`)

> **Stack:** Next.js `16.4.2` (App Router), React `19.3.1`, TypeScript `6.0.3`, Tailwind CSS v4 (`@tailwindcss/postcss`) + modular domain CSS, `lucide-react`  
> **Typography:** **Poppins** (`400`, `500`, `600`, `700`) loaded via `next/font/google` (`--font-poppins`)  
> **Mode:** Native V2 API mode (`NEXT_PUBLIC_CANDIDATES_MODE=api`) communicating exclusively through Next.js BFF proxy routes to Spring Boot (`http://127.0.0.1:18080`)

---

## 1. High-Level Architecture & BFF Security Model

The frontend never calls Spring Boot directly from the browser and never exposes the raw Spring JWT to client-side JavaScript (`localStorage` is not used for auth). Instead, **Next.js Route Handlers (`src/app/api/**`) act as a Backend-for-Frontend (BFF)**:

```mermaid
flowchart LR
    Browser["Browser (React 19 UI)<br/>Cookies: sirh_session (HttpOnly) + sirh_csrf"] -->|"Same-origin fetch + X-CSRF-Token"| NextApi["Next.js App Router BFF<br/>(src/app/api/**)"]
    NextApi -->|"Decrypt AES-256-GCM cookie<br/>Verify CSRF + Origin + Host"| Proxy["backend-proxy.ts<br/>backend-session.ts"]
    Proxy -->|"Authorization: Bearer &lt;JWT&gt;"| Spring["Spring Boot Backend<br/>(127.0.0.1:18080)"]
```

### Stateless Session & CSRF Protection (`src/services/backend-session.ts`)
- **Encrypted HttpOnly Cookie (`sirh_session`):** On login (`POST /api/auth/login`), Spring Boot returns an HS256 JWT. Next.js seals `{ token, csrf, expiresAt }` using **AES-256-GCM** (derived from `SESSION_SECRET`) inside an `HttpOnly; SameSite=Lax` cookie. Stateless design survives serverless/multi-process restarts.
- **Double-Submit CSRF (`sirh_csrf` + `X-CSRF-Token`):** Mutating requests (`POST`) validate `Origin` against `Host`, validate `Host` against `NEXT_ALLOWED_HOSTS` (default includes `127.0.0.1:3000,localhost:3000`), and compare `X-CSRF-Token` with the decrypted session CSRF token using `timingSafeEqual`.
- **Automatic Session Expiry Handling:** Every API service detects HTTP `401` and calls `notifySessionExpired()` (`conseiller-auth-api.ts`) to cleanly redirect back to `/connexion`.

---

## 2. Directory Structure

```text
frontend/src/
├── app/
│   ├── layout.tsx                        # Root HTML shell, Poppins Google Font (--font-poppins)
│   ├── globals.css                       # Tailwind v4 + ordered domain CSS imports
│   ├── connexion/page.tsx                # Recruiter login page
│   ├── (workspace)/[role]/
│   │   ├── layout.tsx                    # Workspace AppShell wrapper
│   │   └── [[...path]]/page.tsx          # Dynamic workspace route dispatcher (/app/*)
│   └── api/                              # Next.js BFF Route Handlers -> Spring Boot
│       ├── auth/{login,logout,session}/route.ts
│       ├── candidates/{route.ts,[id]/route.ts,search/v2/route.ts,search/verified/route.ts,...}
│       ├── cv/jobs/{route.ts,[id]/route.ts}
│       └── enrichment/runs/{route.ts,[id]/route.ts,[id]/replay/route.ts,replay/route.ts}
├── components/
│   ├── app-shell.tsx                     # Editorial sidebar (244px), solid topbar (64px), Ctrl+K
│   ├── business-workspace.tsx            # Authenticated workspace gate
│   └── ui.tsx                            # Reusable primitives (Avatar, Badge, Button, ActionLink, Field, Empty)
├── features/                             # Page-level V2 feature views
│   ├── auth-api.tsx                      # Conseiller login form
│   ├── business-dashboard.tsx            # /app dashboard & recent talents
│   ├── search-api.tsx                    # /app/recherche V2 hybrid search, clarifications & live scanner
│   ├── talents-api.tsx                   # /app/talents directory + /app/talents/[id] editorial dossier
│   ├── import-cv-api.tsx                 # /app/importer-cv PDF dropzone, live visual theater & V2 summary
│   └── enrichment.tsx                    # /app/enrichir LinkedIn Apify collector, free replay & live radar
├── services/                             # Typed API clients & V2 domain contracts
│   ├── backend-session.ts                # AES-256-GCM session cookies, CSRF & host allowlist
│   ├── backend-proxy.ts                  # Generic Spring Boot HTTP forwarder
│   ├── conseiller-auth-api.ts            # Login/logout & CSRF header helper
│   ├── extraction-v2-types.ts            # TypeScript mirror of ProfileDraftV2 & NormalizedProfileV1
│   ├── candidates-api.ts                 # GET /api/candidates & /api/candidates/{id}
│   ├── verified-search-api.ts            # POST /api/candidates/search/v2 typed contracts
│   ├── cv-jobs-api.ts                    # POST /api/cv/jobs & polling GET /api/cv/jobs/{id}
│   └── enrichment-api.ts                 # /api/enrichment/runs + replay clients
└── styles/                               # Modular domain stylesheets
    ├── base.css                          # Design tokens, Poppins font-family, form defaults
    ├── shell.css                         # Light sidebar, topbar, responsive drawer
    ├── dashboard.css                     # /app dashboard layout & skeletons
    ├── talents.css                       # /app/talents directory, /app/recherche results & scanner loader
    ├── candidate-detail.css              # /app/talents/[id] asymmetric 2-column editorial dossier
    └── import-cv.css                     # /app/importer-cv PDF theater + /app/enrichir LinkedIn collector
```

---

## 3. Next.js BFF API Proxy Routes

| Next.js Route | Method(s) | Spring Boot Target | CSRF Checked |
|---|---|---|---|
| `/api/auth/login` | `POST` | `POST /api/auth/login` | Same-Origin |
| `/api/auth/logout` | `POST` | Clears local session cookies | Yes |
| `/api/auth/session` | `GET` | Validates encrypted cookie locally | No |
| `/api/candidates` | `GET` | `GET /api/candidates?page=&size=` | No |
| `/api/candidates/[id]` | `GET` | `GET /api/candidates/{id}` | No |
| `/api/candidates/search/v2` | `POST` | `POST /api/candidates/search/v2` | Yes |
| `/api/cv/jobs` | `POST` | `POST /api/cv/jobs` (multipart PDF) | Yes |
| `/api/cv/jobs/[id]` | `GET` | `GET /api/cv/jobs/{id}` | No |
| `/api/enrichment/runs` | `GET`, `POST` | `/api/enrichment/runs` | POST: Yes |
| `/api/enrichment/runs/[id]` | `GET` | `GET /api/enrichment/runs/{id}` | No |
| `/api/enrichment/runs/[id]/replay` | `POST` | `POST /api/enrichment/runs/{id}/replay` | Yes |
| `/api/enrichment/runs/replay` | `POST` | `POST /api/enrichment/runs/replay` | Yes |

---

## 4. Workspace Pages & Interactive Workflows

### 4.1 App Shell (`src/components/app-shell.tsx`)
- **Sidebar (`244px`, `#ffffff`):** Crisp editorial navigation with soft `#ebf3fe` active indicator. In `api` mode, mock-only demo links (`Recherches sauvegardées`, `Sources et collectes`) and fake demo notifications are automatically hidden, leaving the 5 active V2 routes:
  1. **Tableau de bord** (`/app`)
  2. **Recherche** (`/app/recherche`)
  3. **Base de talents** (`/app/talents`)
  4. **Enrichir LinkedIn** (`/app/enrichir`)
  5. **Importer un CV** (`/app/importer-cv`)
- **Topbar (`64px`):** Displays current section title, single-bordered global quick search input (focusable with **`Ctrl + K`** / **`Cmd + K`**), and recruiter account menu with logout.

---

### 4.2 Dashboard (`/app` — `src/features/business-dashboard.tsx`)
- Clean editorial welcome header paired with a single-bordered search bar that navigates directly into `/app/recherche?q=...`.
- Live list of recently indexed candidates fetched from `/api/candidates` with a 4-row shimmer skeleton during initial load and quick links to `/app/importer-cv`, `/app/enrichir`, and `/app/talents`.

---

### 4.3 Hybrid V2 Search & Clarification Flow (`/app/recherche` — `src/features/search-api.tsx`)
Built natively for `VerifiedSearchV2Result`:
1. **Natural-Language Composer + 6 V2 Quick Examples:**
   Showcases mandatory skills + preferences (`idéalement Docker`), salaried durations + `OU` + CEFR languages, nested `(Java et Spring Boot) ou (Python et Django)`, exclusions (`sans PHP`), and English queries.
2. **Stateless Interactive Clarification Loop (Anti-Loop Safe):**
   - When `overallStatus === "CLARIFICATION_REQUIRED"`, renders the assistant's question with **1-click option chips** (`structured_options[]` carrying deterministic `value` directives like `activity_scopes=...`), an **inline custom precision input**, and a **"Lancer la recherche sans préciser"** escape hatch (`forceReady: true`).
   - Selected clarifications appear as removable refinement pills above results; editing the base query resets stale clarifications automatically.
3. **Choreographed Live Loading (`SearchResultsSkeleton`):**
   - Extracts real keywords from the user's query client-side within ~150ms (`Repérés: Spring Boot · PostgreSQL · 2 ans…`).
   - Plays a 60fps `DossierScannerArt` SVG, 4-step pipeline rail (*Lecture → Exploration → Preuves → Classement*), asymptotic top progress bar, live tabular timer, clickable rotating tips (`1/5`), and 3 staggered scanning skeleton cards.
4. **Explainable Results & Progressive Disclosure:**
   - Displays interpreted mandatory & preference criteria cleanly in French, followed by verified candidate cards grouped by status (`Critères établis`, `À revoir`, `Correspondance partielle`, `Non retenu`, `Évaluation incomplète`), each showing per-criterion verdicts, exact verbatim CV quotes, page references, and duration audits (`Durée vérifiée : X mois`).
   - Technical internals (`SQL`, `pgvector`, `RRF`, `telemetry`, `block_id`) are tucked into a discreet collapsible **"Détails techniques de la recherche"** drawer at the bottom so the recruiter view stays clean and human-readable.

---

### 4.4 Base de Talents & Editorial Candidate Dossier (`/app/talents` & `/app/talents/[id]` — `src/features/talents-api.tsx`)
- **Directory (`/app/talents`):** Header with live total count pill, single-bordered instant text search + dynamic city dropdown filter, 4-card shimmer skeleton while loading, and clean 2-column talent cards.
- **Candidate Dossier (`/app/talents/[id]`):**
  - **Asymmetric 2-column editorial layout** (`max-width: 1120px`, `1fr / 336px` sticky summary rail, `68ch` prose measure).
  - **Identity Header:** Name, discreet **`LinkedIn`** source pill (when `profile.source === "APIFY"`), declared title subtitle, residence, clickable `mailto:` / `tel:` links with 1-click copy buttons (or explicit `"Courriel non disponible"` / `"Téléphone non disponible"` for LinkedIn profiles without public contact), and clickable real **Profil LinkedIn** external link (`profile.sourceUrl`).
  - **Main Column:** Chronological **Expériences** (with humanized French date ranges via `formatDateRangeFr`, employment relationship/contract labels, work city, expandable bullet lists, and experience-bound technology chips) and **Projets**.
  - **Sticky Summary Rail:** Grouped **Compétences** (separating skills demonstrated in experience/projects from declared skills, with instant filter & progressive disclosure), **Langues** (with CEFR badges & descriptive levels), **Formations**, and **Certifications**.
  - **Audit Drawer:** Discreet bottom **"Sources du CV et détails d’analyse"** drawer allowing opt-in display of `bloc #N` source badges and plain-French normalization issue summaries.

---

### 4.5 PDF CV Import (`/app/importer-cv` — `src/features/import-cv-api.tsx`)
- **3-Step Progress Header:** *1. Document PDF → 2. Analyse du CV → 3. Résumé & fiche*.
- **Dropzone & Live Preview:** Drag-and-drop PDF area (validates `.pdf` + `≤ 10 Mo`), selected file pill, and embedded `<iframe>` PDF preview.
- **Async Job Polling & SHA-256 Deduplication:** Calls `POST /api/cv/jobs` — if the PDF already exists (`kind === "existing"`), navigates straight to `/app/talents/{candidateId}`; otherwise polls `GET /api/cv/jobs/{jobId}` every 3 seconds with automatic retry/resume on transient network drops.
- **Hero Live Visual Theater (`CvAnalysisLiveStage`):** Split visual showing an animated PDF sheet swept by a Docling optical scan beam (lighting up Identity, Experiences, Skills, Education/Languages blocks) → flowing data conduit (`SHA-256` / `Docling` / `Schéma V2` / `4096-d`) → live candidate dossier card assembling step by step, plus 4-step milestone rail and clickable tips.
- **Post-Extraction Summary (`V2ExtractionSummaryCard`):** Displays extracted name, declared titles, approved residence, concise counts line, detected skills chips, plain-French normalization warnings drawer, and primary **"Ouvrir la fiche candidat"** CTA.

---

### 4.6 LinkedIn Enrichment (`/app/enrichir` — `src/features/enrichment.tsx`)
- **Collection Form:** Search query, optional location, optional current job title, and profile limit (`1–350`) with live Apify cost estimator (`0.10 $/page of 25 + 0.01 $/profile`).
- **Free Dataset Replay:** Collapsible **"Rejouer un dataset Apify existant (0 $ de scraping)"** drawer accepting any `apifyRunId`, plus a 1-click **Rejouer** button on every past run in the history list.
- **Live Collector Stage (`EnrichmentLiveLoader`):** Polls `GET /api/enrichment/runs/{id}` every 3.5s, renders an animated `LinkedInCollectorArt` radar SVG, real-state-aware 4-step pipeline rail (*Connexion/Reprise → Collecte → Indexation V2 → Enregistrement*) reacting to `RUNNING` and `foundProfiles`, live context pills, clickable tips, and 2 scanning LinkedIn preview cards.

---

## 5. Design System & CSS Conventions

- **Font:** **Poppins** loaded via `next/font/google` in `src/app/layout.tsx` (`variable: "--font-poppins"`) and applied globally in `src/styles/base.css`.
- **Visual Craft Principles:**
  - Single-elevation white editorial cards (`#ffffff`, `1px solid #e2eaf2`, `14px` radius) over a calm cool-slate canvas (`#f6f8fb`).
  - Brand accent blue (`#2868ea`), deep navy headings (`#10233f`), semantic emerald/amber/red tones for verification verdicts.
  - Zero decorative AI gradients, zero eyebrow kickers, zero nested card-in-card clutter.
- **CSS Specificity Note (`base.css`):** Global form rules target `input:not([type="checkbox"]):not([type="file"])` with specificity `(0,2,1)`. Any borderless input nested inside a styled wrapper (`.v2-search-input-wrap`, `.v2-skill-search`, `.global-search`, `.v2-talents-search`) explicitly overrides `input:not([type="checkbox"]):not([type="file"]) { border: 0 !important; box-shadow: none !important; }` to prevent double borders.
- **Accessibility & Motion:** All animations use GPU-composited properties (`transform`, `opacity`) with natural ease-out curves (`cubic-bezier(0.22, 1, 0.36, 1)`) and full `@media (prefers-reduced-motion: reduce)` fallbacks.

---

## 6. Running & Configuring Frontend Locally

```powershell
cd frontend
npm ci
$env:NEXT_PUBLIC_CANDIDATES_MODE="api"
npm run dev   # http://127.0.0.1:3000
```

| Env Variable | Default | Purpose |
|---|---|---|
| `NEXT_PUBLIC_CANDIDATES_MODE` | `api` (Docker) | Must be set to `api` to connect to Spring Boot instead of local demo seed data. |
| `SPRING_BOOT_URL` | `http://127.0.0.1:18080` | Internal Spring Boot base URL used by Next.js server-side BFF routes. |
| `SESSION_SECRET` | dev fallback (`required` in prod) | Secret key for AES-256-GCM encryption of the `sirh_session` cookie. |
| `NEXT_ALLOWED_HOSTS` | `localhost:3000,127.0.0.1:3000,...` | Allowed `Host` header values protecting against host-header / CSRF attacks. |

> **Dev HMR Tip (Next.js 16 Turbopack):** If an edit inside a nested `@import "../styles/*.css"` stylesheet does not immediately hot-reload in dev mode, touch `src/app/globals.css` and hard-refresh the browser (`Ctrl + Shift + R`).
