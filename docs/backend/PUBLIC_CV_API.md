# Public CV upload API

Backend contract for the anonymous CV intake (BF-03) and the existing
recruiter-only CV job routes. Spring Boot, base path `/api`.

## Public routes

These two routes are the only anonymous `/api` endpoints besides health and
login (`SecurityConfig`).

### `POST /api/public/cv/jobs`

Anonymous multipart upload. The `file` part must be a PDF (`application/pdf`)
starting with the `%PDF-` signature and no larger than 10 MiB.

Admission is limited to **5 attempts per peer per 60 seconds** (process-local,
keyed by `HttpServletRequest#getRemoteAddr`). The check runs in the controller
after servlet multipart parsing and before the file is buffered and submitted to
the extraction queue. It is not a transport-level upload limit.

| Result | Status | Body |
|---|---|---|
| Accepted | `202` | `{"jobId":"<uuid>"}` |
| Invalid PDF signature | `400` | `{"error":"Signature PDF invalide"}` |
| Missing or non-PDF media type | `415` | `{"error":"Fichier PDF requis"}` |
| File over 10 MiB | `413` | `{"error":"PDF supérieur à 10 Mo"}` |
| Admission limit reached | `429` | empty body |
| Extraction queue full | `429` | `{"error":"File d'attente IA pleine"}` |
| Job storage saturated | `429` | `{"error":"Stockage temporaire des jobs saturé"}` |

The returned `jobId` is a random UUID and is the only receipt for the
submission.

### `GET /api/public/cv/jobs/{id}`

Anonymous status lookup for a public receipt. The response contains status
only; it never exposes extraction output, error details or the candidate ID.

| Result | Status | Body |
|---|---|---|
| Known public receipt | `200` | `{"status":"PENDING" \| "RUNNING" \| "SUCCEEDED" \| "FAILED"}` |
| Unknown or non-public receipt | `404` | empty |

Successful responses set `Cache-Control: no-store`. Recruiter receipts are not
readable through this route.

## Recruiter routes

Both routes require a bearer token with authority `SCOPE_conseiller`
(`401` when unauthenticated, `403` when authenticated without the scope).
Validation and queue behavior are unchanged; the per-peer admission limit does
not apply.

### `POST /api/cv/jobs`

Same multipart request and validation as the public route.

| Result | Status | Body |
|---|---|---|
| Accepted | `202` | `{"jobId":"<uuid>"}` |
| Invalid PDF signature | `400` | `{"error":"Signature PDF invalide"}` |
| Missing or non-PDF media type | `415` | `{"error":"Fichier PDF requis"}` |
| File over 10 MiB | `413` | `{"error":"PDF supérieur à 10 Mo"}` |
| Extraction queue full | `429` | `{"error":"File d'attente IA pleine"}` |
| Job storage saturated | `429` | `{"error":"Stockage temporaire des jobs saturé"}` |

### `GET /api/cv/jobs/{id}`

Full job response for authenticated recruiters.

| Result | Status | Body |
|---|---|---|
| Known job | `200` | `{"jobId":"<uuid>","status":"...","result":{...},"error":"...","candidateId":123}` |
| Unknown job | `404` | `{"error":"Job introuvable"}` |

`result`, `error` and `candidateId` are nullable depending on state. The
status lifecycle is `PENDING` (queued) → `RUNNING` → `SUCCEEDED` (with
`result` and `candidateId`) or `FAILED` (with a French `error` message).

## Job state and limits

- Jobs live in memory only. A restart loses every job and receipt; there is no
  recovery or multi-instance coordination yet.
- A single worker thread processes at most 8 queued jobs. The service keeps at
  most 100 job records and evicts the oldest terminal jobs first; if none can
  be evicted, submission fails with `429`.
- PDF bytes are buffered in the backend before being forwarded to the FastAPI
  extraction service. Queue admission does not reserve durable storage.

## Example

```sh
curl -i -F "file=@cv.pdf;type=application/pdf" https://<host>/api/public/cv/jobs
curl -i https://<host>/api/public/cv/jobs/<jobId>
```
