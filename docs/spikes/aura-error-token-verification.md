# Manual verification plan — Aura API 401/475/429 handling and token renewal

- **Ticket:** [#41](https://github.com/schaefer-peter/immich-frame-curator/issues/41)
- **Follows:** [#24](https://github.com/schaefer-peter/immich-frame-curator/issues/24) ([spike results](aura-spike-results.md), [spike runbook](aura-spike-runbook.md))
- **Status:** **PENDING — LIVE VERIFICATION NOT RUN.** This document is preparation only. It defines the safe manual checklist and result placeholders; it does not record any live Aura observation.
- **Prepared:** 2027-01-02, against `origin/main` `68b08a6` (branch `ticket/41-aura-errors`).
- **No live calls:** No Aura credentials, frame, or network were used to create this document. The "Current adapter behavior" section below is from Java code and non-live tests only.

> **Goal:** safely observe real Aura API behavior for invalid/expired tokens, rate limits/anti-abuse responses, and optional email/password token renewal, then compare it with the Java adapter. **Never fabricate an observation.** If a case cannot be tested safely, record `NOT OBSERVED` or `NOT RUN` with the reason.

## 1. Safety rules (read first)

These rules extend section 2 of the [spike runbook](aura-spike-runbook.md):

- **Use the test account and explicit frame allowlist only** (`AURA_FRAME_ID` in `AURA_FRAME_ALLOWLIST`). Do not touch a family/shared frame.
- **Never deliberately provoke a lockout or sustained rate limit.** Do not run loops, parallel requests, repeated bad-token calls, load tests, or brute-force login attempts.
- **Stop on the first `401`, `475`, or `429`** for that verification step: do not retry it automatically or probe other endpoints to confirm. Record the response and stop. If `475` is observed, stop all Aura traffic for at least 60+ minutes.
- Keep bad-token testing to **at most one synthetic invalid/expired-token request** in a controlled window, preferably a read-only `GET /frames.json`. Do not repeat with another token/endpoint.
- Capture only **redacted status, headers of interest, and response envelope shapes**. Never commit passwords, auth tokens, `x-token-auth`, cookies, AWS credentials, emails, frame/user IDs, or full request/response bodies containing personal data.
- Keep scratch credentials/captures under a private directory (for example `/tmp/opencode/aura-verify-41`, mode `0700`), and delete/scrub them before finishing.
- Do not run real uploads, cleanup, or destructive account-level calls solely for this ticket unless the step explicitly requires a harmless read or login.

## 2. Current adapter behavior (code/tests only, not live observations)

Review these before executing so the comparison is against the exact behavior under test:

- `AuraApiUploadAdapter.requireJsonSuccess(...)`:
  - **HTTP 401:** always special-cased before generic status handling. If login is enabled, deletes the cached token file (`invalidateCachedLoginToken`); throws a **non-retryable** `AuraApiException` containing `HTTP 401` and "not retrying". No automatic same-run renewal or retry. Cleanup aborts remaining targets on 401.
  - **HTTP 429:** classified retryable by `AuraHttpStatuses.isRetryable`; message includes status and an `error`/`message` field from the response when recognizable. The response `Retry-After` header is **not parsed or used**; retries use the sidecar's configured `max-attempts` and `retry-backoff-ms`.
  - **HTTP 475:** **not special-cased.** It is neither 401 nor retryable (not 429/5xx), so it becomes a generic **non-retryable** failure (`HTTP 475`). No lockout-specific pause/state exists in the adapter.
  - **HTTP 5xx and transport exceptions:** retryable. HTTP 200 with an `error` field is non-retryable.
- Token login/renewal (`resolveSession`, `login`, `loadCachedSession`, `saveCachedSession`):
  - Default mode (`AURA_LOGIN_ENABLED=false`): static `AURA_USER_ID` + `AURA_AUTH_TOKEN`; no renewal path.
  - Opt-in login mode (`AURA_LOGIN_ENABLED=true`): loads cached `userId`/`authToken` if present; otherwise `POST /login.json` with email/password and a random UUID used for both `identifier_for_vendor` and `client_device_id`, then atomically writes a `0600` token cache. Corrupt/unreadable cache falls back to login without logging contents.
  - A 401 in login mode deletes the cache but **does not re-login during the same run**; renewal happens on the next run. Login failure returns a clear non-retryable error without writing a cache.
- Existing non-live tests covering this behavior: `AuraApiUploadAdapterTest` (401 non-retry, 429/5xx/network retryable, login cache/reuse, stale-cache invalidation on 401, login failure, redaction) and `AuraApiSpikeFollowupTest` (cleanup 401 abort, 429/retryable abort, update/crop failure classification).

## 3. Operator preflight (no Aura mutation)

- [ ] Confirm test account, `AURA_FRAME_ID`, explicit allowlist, and a private scratch directory (`umask 077`).
- [ ] Decide recording method: redacted manual notes or local redacted capture. Do not log headers/bodies with secrets; do not commit raw captures.
- [ ] Confirm the sidecar build/commit under test (`git rev-parse HEAD`) and record it in the metadata table below.
- [ ] Note whether login mode is currently disabled (token mode) or enabled (email/password renewal mode), and which mode each test uses.
- [ ] Do **not** pre-provoke errors; perform normal read-only checks with pacing between requests.

## 4. Manual verification checklist

### V1 — Invalid/expired token (`401`) response shape

Use one synthetic invalid/expired token on the test account (or an intentionally stale cached token in login mode), one request only.

- [ ] Issue **exactly one** read-only request (for example `GET /frames.json`) with the bad/expired token and headers `x-token-auth`/`x-user-id`; do not retry.
- [ ] Record HTTP status, response `Content-Type`, `Retry-After` if present, and a redacted body shape (for example whether `error`/`message` is top-level or nested, and its wording with no secrets).
- [ ] Note whether the credential path reports a clear auth failure or whether the body looks like anti-abuse/rate limiting (community reports mention write-limit 401s while reads work).
- [ ] Confirm no automatic retry loop occurs (single request observed).
- [ ] If login mode is enabled: confirm whether the stale cached token file is deleted on 401 and whether the **next** run logs in fresh and succeeds (step V2).
- [ ] **Stop this step on the 401**; do not probe writes or repeat.

### V2 — Optional email/password login and token renewal

Only on the test account; stop on any 401/475/429 (except the single expected login success).

- [ ] Fresh login: run with login enabled and no token cache. Record that `POST /login.json` succeeds and returns user ID + auth token (values redacted), and that the cache file exists with mode `0600` and schema keys only.
- [ ] Cache reuse: run again with the same cache. Confirm no second login request occurs and requests use the cached `x-user-id`/`x-token-auth`.
- [ ] Stale/expired cached token renewal: if safe and a single 401 observation is acceptable, replace/arrange a stale cache on the test account, make one request, and record whether the adapter fails clearly (non-retryable) and deletes the cache; then confirm the next run renews via one login and succeeds. Do not loop. If this would risk lockout, mark `NOT RUN — not safely testable` and rely on non-live tests.
- [ ] Optional login failure: only if safely testable with the throwaway account; make **one** attempt with an invalid credential, record the status/redacted envelope, and confirm no cache is written and no secret leaks in the sidecar error/result output. Otherwise mark `NOT RUN`.
- [ ] Record whether token expiry/lifetime was observable naturally; do not run expiry experiments.

### V3 — Rate limit (`429`) behavior

**Do not provoke.** Only observe if a 429 occurs naturally during already-required paced traffic (for example one normal read/login or the V2 flow).

- [ ] If a 429 is encountered, record: endpoint/method, HTTP status, `Retry-After` header (present/value), response headers of interest, redacted body envelope shape, and whether any writes had already succeeded.
- [ ] Stop the step immediately on the first 429; do not retry in a loop. Do not attempt to trigger a second 429.
- [ ] Compare observed envelope and retry guidance with adapter classification (429 retryable; `Retry-After` ignored; sidecar backoff settings).
- [ ] If no 429 was naturally encountered, record `NOT OBSERVED — not deliberately provoked`.

### V4 — Anti-abuse / lockout (`475`) behavior

**Do not provoke.** Only observe if a 475 occurs naturally while performing V1–V3.

- [ ] If a 475 is encountered, stop all Aura traffic immediately (at least 60+ minutes), and record: endpoint/method, HTTP status, `Retry-After` header if any, redacted body shape, whether reads still work (only after the required pause and only if safe), and any lockout wording.
- [ ] Do not retry 475, do not test additional endpoints to map lockout scope, and do not attempt to find the exact unlock threshold.
- [ ] Compare with adapter behavior: current code treats 475 as a generic non-retryable failure with no lockout-specific handling or pause guidance.
- [ ] If no 475 was observed, record `NOT OBSERVED — not deliberately provoked`.

### V5 — Incidental error observations

- [ ] If a 5xx, network error, or HTTP 200 `{error: ...}` occurs during safe steps, optionally record status/redacted envelope/retry outcome. Stop on repeated failures; do not provoke.
- [ ] Note any observed discrepancy in `Retry-After`, envelope fields, or token-invalid signaling for the comparison table.

## 5. Result placeholders (fill after execution — currently empty)

### 5.1 Run metadata

| Field | Value |
| --- | --- |
| Status after run (PASS / PARTIAL / FAIL / BLOCKED) | **PENDING — NOT RUN** |
| Operator | |
| Date/time (UTC) | |
| Repo commit under test | |
| Auth mode(s) used (token / login renewal) | |
| Frame allowlist check result | |
| Scratch evidence path (redacted/local, deleted after) | |
| Secrets redaction verified by (initials) | |

### 5.2 Observations

| Test | Result (`PASS`/`PARTIAL`/`FAIL`/`NOT RUN`/`NOT OBSERVED`) | HTTP status | `Retry-After` present/value | Redacted response envelope / error shape | Sidecar/adapter observed behavior | Matches current adapter? (`YES`/`NO`/`TBD`) |
| --- | --- | --- | --- | --- | --- | --- |
| V1 bad/expired token (one request) | **PENDING** | | | | | |
| V2 fresh login + cache | **PENDING** | | | | | |
| V2 cache reuse | **PENDING** | | | | | |
| V2 stale-token 401 + next-run renewal | **PENDING** | | | | | |
| V2 login failure (optional) | **PENDING** | | | | | |
| V3 rate limit (`429`) | **PENDING** | | | | | |
| V4 anti-abuse/lockout (`475`) | **PENDING** | | | | | |
| V5 incidental 5xx/network/200-error | **PENDING** | | | | | |

### 5.3 Comparison against the Java adapter

| Topic | Observed live behavior | Current adapter behavior | Deviation? | Follow-up needed? |
| --- | --- | --- | --- | --- |
| 401 classification / retry | Pending | Non-retryable, cache invalidated only when login enabled, no same-run retry | TBD | TBD |
| 401 meaning (bad token vs write anti-abuse) | Pending | Any 401 is treated as auth failure and may delete cached token | TBD | TBD |
| 429 classification / `Retry-After` | Pending | Retryable; `Retry-After` ignored; uses configured backoff | TBD | TBD |
| 475 classification / lockout pause | Pending | Generic non-retryable failure; no special lockout handling/pause | TBD | TBD (likely follow-up if 475 confirmed as lockout) |
| Login/renewal cache and 401 renewal timing | Pending | Cache reused; 401 deletes cache and renews only on next run | TBD | TBD |
| Error envelope shapes | Pending | Reads `error`/`message` defensively; no raw bodies echoed | TBD | TBD |

### 5.4 Deviations / follow-up tickets (fill only from real observations)

| ID | Observed behavior | Adapter impact | Follow-up ticket/comment |
| --- | --- | --- | --- |
| | | | |

## 6. Acceptance checklist for ticket #41 (leave unchecked until live execution)

- [ ] Controlled bad/expired-token and rate-limit/anti-abuse behavior documented in `docs/spikes/` (no deliberate lockout; stopped on 401/475/429).
- [ ] Optional email/password login renewal behavior documented if safely testable (or marked not safely testable with reason).
- [ ] Findings compared against adapter error classification/retry behavior; deviations recorded for a follow-up code ticket if needed.
- [ ] No secrets, tokens, cookies, or personal data committed.

## 7. Cleanup and completion

1. Confirm all scratch credentials, redacted captures, and token caches created for this check are deleted or scrubbed.
2. Re-read this document before committing: no raw tokens, passwords, emails, frame/user IDs, cookies, or full response bodies.
3. Fill the result tables with only real observations; leave untested items marked `NOT RUN`/`NOT OBSERVED` with reasons.
4. If a deviation requires code changes, open/comment on a follow-up code ticket (outside this ticket's `docs/spikes/**` scope).
