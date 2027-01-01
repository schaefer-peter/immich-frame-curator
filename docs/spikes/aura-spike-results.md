# Manual Aura Aspen spike — results and observations

- **Ticket:** [#24](https://github.com/schaefer-peter/immich-frame-curator/issues/24)
- **Parent spec:** [#20](https://github.com/schaefer-peter/immich-frame-curator/issues/20)
- **Status:** **PENDING HUMAN EXECUTION — NOT YET VERIFIED against a real Aspen.**
- **Observed results:** **None recorded.** The automated environment that created this template has no live Aura credentials or real frame. Do not interpret any expected value in the runbook as an observation.
- **Runbook:** [`docs/spikes/aura-spike-runbook.md`](aura-spike-runbook.md)

> Fill in the fields below during/after executing the runbook. Redact all secrets, tokens, cookies, credentials, and any sensitive personal data before committing. Do not commit raw logs/captures. Change the status line above to reflect the actual outcome only after a human runs the spike.

## 1. Spike metadata

| Field | Value (fill in) |
| --- | --- |
| Status after run (PASS / PARTIAL / FAIL / BLOCKED) | _pending_ |
| Operator | |
| Date/time (UTC) | |
| Repo commit under test (this doc + code) | |
| Community uploader used / commit or version | |
| Python version / OS / network | |
| Frame model / firmware / display aspect ratio | |
| Explicit frame ID allowlist value (masked or full per sharing policy) | |
| Allowlist check result (exact `AURA_FRAME_ID` matched in `/frames.json`) | |
| Test account email (masked) | |
| Auth mode(s) tested (pre-provisioned user/token, email/password) | |
| Secrets redaction verified by (initials) | |
| Evidence location (redacted only, not committed if sensitive) | |

## 2. Test images

| Label | File name | Dimensions (W×H) | Orientation/EXIF | Explicit `taken_at` sent | Size (bytes) | SHA-256 | MD5 base64 | Notes |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Landscape test | | | | | | | | |
| Portrait test | | | | | | | | |
| EXIF-control (optional) | | | | | | | | |

## 3. Pre-spike baseline

| Field | Value |
| --- | --- |
| Frame asset count before spike | |
| Existing asset IDs/MD5s snapshot (redacted or stored locally) | |
| Frame app/slideshow state notes | |

## 4. Test case results

Use `PASS`, `FAIL`, `PARTIAL`, `BLOCKED`, or `NOT RUN` for each result.

### T1 — Login and token

| Field | Value |
| --- | --- |
| Result | _NOT RUN_ |
| Expected | `POST /login.json` returns `result.current_user.id` + `auth_token`; `x-token-auth`/`x-user-id` headers authenticate later reads; pre-provisioned token works without password |
| Observed | |
| Status/error shapes (redacted) | |
| Evidence (redacted) | |
| Deviations/notes | |

### T2 — Frame allowlist and read-only preflight

| Field | Value |
| --- | --- |
| Result | _NOT RUN_ |
| Expected | Exact `AURA_FRAME_ID` present in `/frames.json`; script aborts on mismatch; frame metadata and asset listing captured |
| Observed | |
| Asset listing response keys / hidden-asset behavior | |
| `selected` on asset vs `asset_settings` observation | |
| Deviations/notes | |

### T3 — Upload happy path

| Field | Value |
| --- | --- |
| Result | _NOT RUN_ |
| Expected | `select_asset` → S3 upload (Cognito temp creds, bucket/region) → `batch_update`; asset visible on frame and in listing; MD5 base64 matches |
| Upload request sequence + timings | |
| `select_asset` response | |
| Cognito/S3 details observed (pool, bucket, key, ETag; redact creds) | |
| MD5 base64 sent / observed server `md5_hash` | |
| `batch_update` response (`ids`, `successes`, errors) | |
| Created sink asset ID (redacted/masked as needed) | |
| SQS poll needed? (yes/no/unknown) | |
| Time until visible on frame | |
| Deviations/notes | |

### T4 — `taken_at` and EXIF independence

| Field | Value |
| --- | --- |
| Result | _NOT RUN_ |
| Expected | Explicit `taken_at` drives displayed capture date; EXIF date/orientation is ignored for dating (note any location-EXIF behavior separately) |
| `taken_at` format accepted | |
| Returned `taken_at` / `taken_at_granularity` | |
| Date displayed in app/frame | |
| EXIF-control result | |
| `update_taken_at_date` request/response/effect | |
| Deviations/notes | |

### T5 — Idempotent re-upload via `local_identifier`

| Field | Value |
| --- | --- |
| Result | _NOT RUN_ |
| Expected | Same `local_identifier` re-upload updates/reuses existing Aura asset instead of creating duplicate |
| Same asset `id` after re-upload? | |
| Frame asset count before/after | |
| `get_asset_by_local_identifier` result | |
| Old/new `file_name`/`md5_hash` behavior | |
| Per-frame visibility preserved? | |
| Duplicate/orphan behavior observed | |
| Deviations/notes | |

### T6 — Removal

| Field | Value |
| --- | --- |
| Result | _NOT RUN_ |
| Expected | `remove_asset` disassociates only the tracked test asset from frame; returns `number_failed`; account-level/S3 behavior recorded; no bulk delete |
| Endpoint/body/response | |
| Frame listing/count after removal | |
| Still found by local_identifier lookup? | |
| S3/account-level retention observed | |
| `exclude_asset` / `select_asset` / delete distinction | |
| Frame state restored to baseline? | |
| Deviations/notes | |

### T7 — Crop / fit / visible-area behavior

| Field | Value |
| --- | --- |
| Result | _NOT RUN_ |
| Expected | Landscape defaults to crop and portrait to fit via the visible-area/crop mechanism; exact rect field format and `/assets/crop.json` behavior captured |
| Geometry fields before/after (exact values/formats) | |
| Landscape default rendering + crop values | |
| Portrait fit mechanism + values | |
| `rotation_cw` behavior | |
| Response from `/assets/crop.json` | |
| Time until frame renders change | |
| Deviations/notes | |

### T8 — Auth failure, rate limits, and error envelopes (record only what is observed safely)

| Field | Value |
| --- | --- |
| Result | _NOT RUN_ |
| Expected | 401 produces clear failure without silent retry loop; 429/475/5xx/network error shapes and `Retry-After` (if any) recorded; no deliberate lockout provoked |
| Invalid-token response observed (if safely tested once) | |
| Error envelope shapes captured | |
| Rate-limit/anti-abuse observations | |
| Client-identity notes (user-agent/device ID, masked) | |
| Deviations/notes | |

## 5. Request/response capture matrix for the Java adapter

Record redacted shapes/examples. Do not paste secrets or raw tokens.

| Endpoint / operation | Method + path (incl. version) | Request shape (redacted) | Status + response shape (redacted) | Notes / deviations |
| --- | --- | --- | --- | --- |
| Login | | | | |
| List frames | | | | |
| Get frame | | | | |
| List frame assets (default + `filter=all`) | | | | |
| Get asset by `local_identifier` | | | | |
| Select asset | | | | |
| Batch update | | | | |
| Update taken_at date | | | | |
| Crop asset | | | | |
| Remove asset | | | | |
| Exclude asset (if tested) | | | | |
| Cognito `GetId` / `GetCredentialsForIdentity` | | | | |
| S3 `PutObject` | | | | |
| SQS poll (if used) | | | | |

Additional adapter-relevant observations:

- Base URL/version/HTTP version:
- Default headers / auth headers (names only; values redacted):
- `data_uti` values observed:
- Date/time format details and timezone behavior:
- Partial `successes` / per-item attribution behavior:
- Error envelope and HTTP status mapping:
- Retry/backoff/rate-limit behavior:

## 6. Spec assumption confirmation

| # | Assumption | Confirmed? (YES/NO/PARTIAL/UNVERIFIED) | Observed reality | Adapter impact |
| --- | --- | --- | --- | --- |
| A1 | API base/version `https://api.pushd.com/v5`, JSON/HTTP2, auth headers | _UNVERIFIED_ | | |
| A2 | Login returns id/auth_token; pre-provisioned token works without password | _UNVERIFIED_ | | |
| A3 | Frame allowlist enforced by our code (not API) | _UNVERIFIED_ | | |
| A4 | Upload flow `select_asset` → S3 → `batch_update`; SQS optional/required | _UNVERIFIED_ | | |
| A5 | Cognito pool + S3 bucket/region/key upload | _UNVERIFIED_ | | |
| A6 | `md5_hash` = base64 of raw MD5 digest | _UNVERIFIED_ | | |
| A7 | `batch_update` fields and `selected` flag semantics | _UNVERIFIED_ | | |
| A8 | Image preparation constraints (≤ 2048 px, JPEG sRGB, ≤ 9.5 MB) | _UNVERIFIED_ | | |
| A9 | Explicit `taken_at` controls date; EXIF not relied upon | _UNVERIFIED_ | | |
| A10 | Idempotent update via same `local_identifier` | _UNVERIFIED_ | | |
| A11 | Landscape crop / portrait fit via visible-area/crop mechanism | _UNVERIFIED_ | | |
| A12 | `remove_asset` disassociates tracked asset only; safe cleanup | _UNVERIFIED_ | | |
| A13 | 401 clear failure; 429/5xx retry; anti-abuse/475 behavior | _UNVERIFIED_ | | |
| A14 | No forced `goto`/show-first needed in v1 | _UNVERIFIED_ | | |
| A15 | Error/response shapes and drift (`num_assets`, `filter=all`) | _UNVERIFIED_ | | |

## 7. Deviations from spec assumptions (for the adapter ticket)

Record every deviation, even minor ones. If none were found, state "None observed" only after execution.

| ID | Spec assumption affected | Expected | Observed | Impact / required adapter change | Follow-up ticket/comment |
| --- | --- | --- | --- | --- | --- |
| D1 | | | | | |

## 8. Cleanup verification

| Check | Result |
| --- | --- |
| All test assets created during spike listed by sink asset ID / local_identifier | |
| Test assets removed from allowlisted frame | |
| Frame asset count restored / leftover documented | |
| Account-level/S3 leftover test data documented | |
| Raw logs/captures/credentials removed or scrubbed | |
| Evidence contains no secrets (operator initials) | |
