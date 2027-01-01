# Manual Aura Aspen spike runbook

- **Ticket:** [#24](https://github.com/schaefer-peter/immich-frame-curator/issues/24) (parent spec: [#20](https://github.com/schaefer-peter/immich-frame-curator/issues/20))
- **Status:** **Completed — manually executed against a real Aspen on 2027-01-01.**
- **Automation note:** The automated environment that authored this runbook has no live Aura credentials, no real Aspen frame, and no access to the operator's network. The runbook's API details were expectations collected from the community Python uploader references; they were confirmed or corrected by a human operator against the real frame. See the results file for observed behavior.
- **Blocks:** the Java Aura API adapter ticket. The results file now records the validated behavior and deviations for the adapter.
- **Results file:** [`docs/spikes/aura-spike-results.md`](aura-spike-results.md) — completed observations and deviations from the real Aspen.
- **Follow-up verification (pending):** [`docs/spikes/aura-error-token-verification.md`](aura-error-token-verification.md) — manual plan/checklist for ticket #41 (401/475/429 and token renewal); **not yet executed**.

## 1. Purpose and scope

Run a controlled, one-image spike against the real Aura Frames Aspen (1600×1200, 4:3) using a community Python uploader as the baseline, and record enough request/response detail to implement the thin Java `AuraApiUploadAdapter` behind `UploadPort`.

Must verify:

1. Login and token handling (pre-provisioned `x-token-auth` / `x-user-id`, plus optional email/password login).
2. Upload of one prepared test image to one explicitly allowlisted frame.
3. Explicit `taken_at` capture date, including behavior with/without EXIF dates.
4. Idempotent re-upload using the same `local_identifier` (update vs duplicate).
5. Removal (`remove_asset` semantics and whether the asset remains in the account/frame listings).
6. Crop/fit behavior for landscape and portrait images using Aura's visible-area/crop mechanism.

Also capture the exact HTTP/S3/Cognito request and response shapes needed by the Java adapter.

Out of scope: forced immediate display (`goto`/show-first), videos, playlists, email-based upload, multi-frame orchestration, and production automation. This spike is a manual, one-frame, one-to-few-image experiment.

## 2. Safety and secret-handling rules (read first)

### Frame safety

- **Explicit frame-ID allowlist is mandatory.** Set `AURA_FRAME_ID` to one exact frame ID. Every script/command must fetch `/frames.json` and abort unless exactly that ID is present and is the only frame used. Never "pick the only frame", never match by name/substring, and never run against a family/shared frame.
- Prefer a dedicated test account and/or a frame you can afford to disturb. Record the pre-spike frame asset count and asset IDs before uploading anything.
- Upload **one synthetic test image at a time** (use known dimensions, no private content). Track the `local_identifier`, returned sink asset ID, and S3 key you create.
- **Only remove assets you created during this spike.** Never bulk-clear, never run `sync`/hard-delete against the frame, and never touch pre-existing assets.
- Verify cleanup at the end: the test asset is removed from the allowlisted frame (and record whether it still exists account-wide).

### Secret safety

- Never log, echo, screenshot, commit, or paste passwords, auth tokens, `x-token-auth`, cookies, AWS access keys/secret keys/session tokens, or unredacted `.env`/config files.
- Load credentials from a `chmod 600` file or hidden interactive prompt (`read -rsp`), not from shell history/command arguments. Keep scratch files under a `0700` directory such as `/tmp/opencode/aura-spike`.
- The original community client (`zmanowar/auraframes`) is **not** reliably secret-redacting: it writes `logs/file_*.log` and logs request/response data (and its README/implementation can expose headers/bodies in debug logs). Run it from an isolated directory, avoid attaching raw logs to the ticket, and redact any captured traffic before sharing. The newer `pushframe` fork adds redaction for `password`, `auth_token`, and `x-token-auth`, but still treat all logs as sensitive.
- Prefer recording request/response **shapes** and redacted samples. Mask frame IDs, user IDs, emails, S3 keys (if considered sensitive), and all credential values in evidence committed under `docs/spikes/`.
- Do not commit raw HAR files, mitmproxy captures, log files, screenshots showing account data, or environment files. Keep them in the scratch directory and delete/scrub them before finishing.
- Only intercept traffic on your own account/device. If using a local proxy, use a throwaway test account where possible and remove proxy certificates afterward.

### API/account safety

- This is an unofficial, undocumented private API. Use your own account at your own risk and respect Aura's terms; endpoints and behavior can change without notice.
- The upstream community projects report an anti-abuse write limiter: writes can return HTTP `401` while reads still work, and login/requests can return a non-standard HTTP `475` lockout. Do **not** probe aggressively, do not retry `401` in a loop, and stop for at least 60+ minutes if a lockout is reported.
- Use sequential requests with a delay (the spec default is 2 s between assets; for the spike, sleep a few seconds between write steps). Do not parallelize uploads or fire repeated `goto`/refresh requests to make the frame update faster.
- Do not test 401 handling by deliberately locking out the account. A single invalid-token request is enough if testing auth failure; otherwise record the observed behavior from normal flow/upstream notes and mark it unverified.

## 3. Prerequisites

### Tools and accounts

- Python 3 virtual environment (`python3 -m venv`) with `pip`.
- `git`, `curl` (for read-only sanity checks if desired), and `jq` optional.
- Aura account credentials:
  - Pre-provisioned `AURA_USER_ID` and `AURA_AUTH_TOKEN` (primary model in the spec), **and** test account email/password if testing optional login/renewal.
  - Note: the community client gets credentials from environment variables, but the original `auraframes` README mentions `AURA_USERNAME` while its code defaults to `AURA_EMAIL`; pass credentials explicitly to `login(email, password)` or set the variable the code actually reads.
- The exact target **Aspen frame ID** (`AURA_FRAME_ID`) and confirmation of its dimensions/display aspect ratio (1600×1200, 4:3).
- Two synthetic test images:
  - A **non-4:3 landscape** image (e.g. 2048×1024 or 1600×900) with a known capture timestamp, within the sidecar constraints (JPEG, sRGB, long edge ≤ 2048 px, < 9.5 MB). Use a visually identifiable pattern/marker so crop vs fit is obvious on the frame.
  - A **non-4:3 portrait** image (e.g. 1024×2048) with the same known capture timestamp.
  - Optional third image with an **EXIF DateTimeOriginal** and/or EXIF orientation differing from the explicit `taken_at`, to prove the spec's "Aura ignores EXIF / explicit `taken_at` wins" assumption.

### Community Python uploader baseline

The ticket asks for the community Python uploader as baseline. Use one of these (record the exact commit/version in the results):

1. **Original reverse-engineering client:** [`zmanowar/auraframes`](https://github.com/zmanowar/auraframes)
   - Last reviewed commit for this runbook: `b34abc9ad1affa08645a1366aeea5dd4a5b93d0c` (2026-12-05).
   - Implements login, frame/asset reads, `select_asset`, S3 upload + MD5, `batch_update`, `remove_asset`, `update_taken_at_date`, and `crop_asset`.
   - Caveats: `upload_images` is a TODO/stub and `upload_image` expects an existing `Asset` object; its `requirements.txt` pins older `httpx`/`pydantic` v1/Pillow versions, so use an isolated Python 3.11 venv or prefer the maintained fork below for actual uploads. Its `Asset` model has many required fields, making a fresh-asset script awkward.
2. **Maintained fork / CLI:** [`coredmp95/pushframe`](https://github.com/coredmp95/pushframe) (PyPI `pushframe`, reviewed 5.1.42 on 2027-01-01; a renamed, heavily extended fork of `auraframes`).
   - Adds `AssetPartial`/batched upload support, redaction, rate-limit awareness, and a `push` command that uploads from a directory.
   - **Important:** normal `pushframe push` generates a fresh random UUID `local_identifier` per uploaded file and dedupes by content MD5; it does **not** exercise re-uploading the same `local_identifier`. It also does not wire `crop_asset` into the sync flow. Use `pushframe` as the baseline for login/token, upload shape, and read/verification, and use a small targeted script (library calls) for the same-`local_identifier` re-upload and crop/fit cases.
   - `pushframe` upstream docs contain "live-confirmed" notes from its author (for example around `filter=all`, `asset_settings.selected`, HTTP 475, and client-identity fingerprinting). Treat those as hypotheses to re-confirm on your own frame, not as our observations.

Record both versions/commits used, even if one is only used for comparison.

## 4. Environment setup and secret loading

Create an isolated workspace and load secrets without echoing them:

```bash
umask 077
mkdir -p /tmp/opencode/aura-spike
cd /tmp/opencode/aura-spike
python3.11 -m venv venv
. venv/bin/activate
pip install --upgrade pip

# Option A: original client (pin per its requirements)
git clone https://github.com/zmanowar/auraframes.git auraframes
git -C auraframes checkout b34abc9ad1affa08645a1366aeea5dd4a5b93d0c
pip install -r auraframes/requirements.txt

# Option B: maintained fork/CLI (recommended for the upload path)
# pip install 'pushframe==5.1.42'   # or install from a pinned git checkout
```

Load secret values interactively (do not paste them into a shared terminal, commit them, or pass them as CLI args):

```bash
read -rsp 'Aura test email: ' AURA_EMAIL; echo
read -rsp 'Aura test password: ' AURA_PASSWORD; echo
read -rsp 'Aura user id (for token mode): ' AURA_USER_ID; echo
read -rsp 'Aura auth token (for token mode): ' AURA_AUTH_TOKEN; echo
read -r 'Allowlisted frame ID: ' AURA_FRAME_ID
export AURA_EMAIL AURA_PASSWORD AURA_USER_ID AURA_AUTH_TOKEN AURA_FRAME_ID

# For the maintained client, use a unique per-install device identifier and
# a current app user agent if the client exposes them as settings.
# export PUSHFRAME_DEVICE_IDENTIFIER="$(uuidgen)"
# export AURA_DEVICE_IDENTIFIER="$PUSHFRAME_DEVICE_IDENTIFIER"
# export PUSHFRAME_CONFIG_FILE=/tmp/opencode/aura-spike/config.json
```

Prepare the test image(s) in `/tmp/opencode/aura-spike/images/` with distinct names, known dimensions, a known capture date (for example `2019-07-04T12:00:00.000000Z`), and record their byte size and MD5 (base64 of raw MD5 digest, plus hex for your own reference). Check the image is not larger than 9.5 MB and its long edge is ≤ 2048 px if you want to mirror the sidecar preparation path.

If capturing request/response evidence, run with a redaction convention from the start: replace auth headers, tokens, passwords, cookies, and AWS credentials with `***REDACTED***` before anything is saved or pasted.

## 5. Baseline verification procedure

Run each step slowly (sleep at least 2–5 s between writes) and fill in the corresponding section of `aura-spike-results.md` as you go. Capture method, URL path, status code, and redacted request/response shape for every call.

### Step A — Read-only preflight and frame allowlist

1. Authenticate using the pre-provisioned token path first: instantiate the client, set default headers `x-token-auth: $AURA_AUTH_TOKEN` and `x-user-id: $AURA_USER_ID` (or `resume_session` in `pushframe`), then call `GET /frames.json`. Do not call `login.json` yet if you specifically want to validate pre-provisioned token reuse.
2. Assert exactly one frame with ID equal to `$AURA_FRAME_ID`; abort immediately if the ID is missing or does not match. Do not fall back to "the only frame".
3. Call `GET /frames/{frame_id}.json`. Record the frame fields (id masked, name masked if desired, software/firmware, orientation, `display_aspect_ratio`, `num_assets` / `total_asset_count`, queue URL presence — redact IDs/URLs as needed).
4. Call `GET /frames/{frame_id}/assets.json?limit=1000` (also test `&filter=all` if supported; note whether default omits hidden assets). Record the response envelope keys (`assets`, `asset_settings`, `next_page_cursor`, etc.), total count, and snapshot of existing asset IDs/MD5s. Confirm whether `selected` differs between the asset object and `asset_settings` row.
5. Record baseline frame state and take a photo of the frame UI if useful (avoid including private photos if sharing publicly).

### Step B — Login and token details

1. On the **test account**, call `POST /login.json` with the community payload shape and record the redacted request/response:
   - Request expectation: `{"user":{"email":"...","password":"..."},"locale":"en-US","app_identifier":"com.pushd.client","identifier_for_vendor":"...","client_device_id":"..."}`
   - Response expectation: `result.current_user` containing `id`, `auth_token`, profile fields; note exact status code, error envelope shape, cookies, and whether HTTP/2 is required.
2. Verify that using only the returned `id` + `auth_token` in `x-token-auth` and `x-user-id` works for a subsequent `GET /frames.json` without sending email/password again.
3. Record any token format/length metadata only in masked form (e.g. "opaque token, ~N chars"), never the token itself. Do not run token-expiry/lockout experiments; note them as unverified unless observed naturally.
4. Record whether a bad/expired token yields HTTP 401 with an `error`/`message` envelope, and what the body shape is (only if safe to test with a single synthetic invalid token; do not loop).

### Step C — Upload happy path (one image)

Goal: confirm the exact sequence and fields needed by the Java adapter, and get one asset onto the allowlisted frame.

1. Generate a deterministic `local_identifier` (UUID string) for the test image and record it. For this first upload, `pushframe`'s `push --frame "$AURA_FRAME_ID" --limit 1` dry run can be used to confirm the plan text shows the correct frame ID/name and only the one test file; then apply with `--yes --apply` only after checking the dry-run output. Prefer a custom script with explicit frame-ID assertion if you want full control over `local_identifier` and request capture.
2. Expected client flow to confirm and record:
   1. `POST /frames/{frame_id}/select_asset.json` with body `{"assets":[{"asset_local_identifier":"<local_identifier>"}]}` (or `{"asset_id":"..."}` for existing assets). Record response (`{"number_failed": ...}` expectation).
   2. Optional/legacy SQS poll on the frame queue (record whether upload actually needs it; note queue URL source/redaction). Test whether omitting the SQS poll still works.
   3. AWS Cognito unauthenticated identity: region `us-east-1`, upload pool `us-east-1:b92826c0-8274-43db-abff-136977c13598` (confirm current value in the client); `GetId` + `GetCredentialsForIdentity`. Record request/response shape, credential field names and expiry duration (redact credentials).
   4. S3 `PutObject`: bucket `images.senseapp.co`, region `us-east-1`, key `<uuid><extension>` (client uses `.jpg`/original suffix), body is the prepared JPEG bytes. Record required headers, content type, key format, response ETag, and whether signed URLs/ACLs/encryption are required.
   5. Compute `md5_hash` as **base64 of the raw MD5 digest** of the uploaded bytes (not hex, not uppercase) and record the value; verify server-side equality by re-reading the asset.
   6. `PUT /assets/batch_update.json` with body `{"assets":[{ ...fields... }]}`. Expected fields to capture exactly: `data_uti` (for JPEG upload `public.jpeg` in the fork), `favorite`, `file_name` (S3 key), `height`, `width`, `local_identifier`, `location`, `md5_hash`, `modified_at`, `orientation`, `selected`, `taken_at`, `upload_priority`. Record response (`ids`, `successes` shape, per-item acknowledgement, error envelope).
   7. Poll/read back via `GET /frames/{frame_id}/assets.json` and `GET /assets/asset_for_local_identifier.json?local_identifier=...`; record the created asset `id`, fields, `asset_settings` row, and whether the frame displays it.
3. Record exact endpoint base/version (`https://api.pushd.com/v5` expected), user-agent, content-type, and HTTP version observed.
4. After the image appears, record how long it took and whether any extra refresh call was needed (do not issue `goto`).

### Step D — `taken_at` and EXIF independence

1. For the upload in Step C, send an explicit `taken_at` distinct from today (and distinct from any EXIF date in the image). Record the request date format (community format `%Y-%m-%dT%H:%M:%S.%fZ`, e.g. `2019-07-04T12:00:00.000000Z`; also test a millisecond-precision value if relevant) and the resulting asset `taken_at` / `taken_at_granularity` fields.
2. Verify the display date shown by the Aura app/frame (e.g. date overlay / app info) matches the explicit `taken_at`, not the file's EXIF date.
3. Optional control upload (same content, different `local_identifier`) with a different EXIF DateTimeOriginal and an explicit `taken_at`; confirm `taken_at` wins. If testing without `taken_at` is safe, record whether the server infers date from EXIF, upload time, or leaves it null; do not assume.
4. Test `POST /assets/update_taken_at_date.json` on the test asset with `{"taken_at":"...","taken_at_granularity":"...","id":"..."}` (or local-identifier variant). Record request/response and whether the displayed date updates. Note the exact allowed `taken_at_granularity` values observed.
5. Record whether EXIF orientation/location inside the file affected anything; note dual behavior if the server parses location EXIF (community notes suggest location EXIF may be read) while display date comes from `taken_at`.

### Step E — Idempotent re-upload via `local_identifier`

1. Modify the test image bytes (e.g. add a marker or change color) but reuse the **exact same `local_identifier`**. Re-run the select asset + S3 put + `batch_update` flow with the same `local_identifier`, new `file_name`/`md5_hash`/dimensions/timestamp as appropriate.
2. Record:
   - Does the API return the same asset `id`, or create a duplicate?
   - Does the frame asset count stay the same? Does `get_asset_by_local_identifier` return the updated `file_name`/`md5_hash`/`taken_at`?
   - Are old S3 objects orphaned/retained? Does the frame show the new image?
   - Is `selected` preserved per-frame in `asset_settings` after re-upload?
   - What does the API do when the same `local_identifier` is sent twice with identical bytes?
3. Also record the behavior of `local_identifier` lookup before/after removal, and confirm the deterministic UUIDv5 requirement can be satisfied (the API appears to treat it as an opaque string — verify no UUID-version restriction).

### Step F — Removal

1. Use `POST /frames/{frame_id}/remove_asset.json` with body `{"assets":[{"asset_id":"<sink asset id>"}]}` (and/or `{"asset_local_identifier":"<local_identifier>"}`) for **only** the test asset(s) created during this spike.
2. Record response (`{"number_failed": ...}` expectation), status code, and timing.
3. Verify:
   - `GET /frames/{frame_id}/assets.json` no longer includes the asset (test `filter` default vs `all`).
   - Frame asset count decremented; asset is gone from the frame/app slideshow.
   - `GET /assets/asset_for_local_identifier.json?local_identifier=...` still finds the asset (community notes removal disassociates from frame only, does not delete S3/Glacier) — record exact behavior.
   - Whether `DELETE /assets/{id}.json` or `POST /assets/destroy_by_local_identifier.json` is needed for account-level cleanup, and whether it is safe/necessary. Do not call destructive account-level delete unless you understand and record its scope; prefer leaving disassociated test data over deleting unrelated content.
4. Record distinction between `remove_asset.json`, `exclude_asset` (no `.json` suffix per community fork; hides from slideshow, remains in app/list), and `select_asset` (inverse/unhide). Capture exact request/response shapes and whether batch arrays work.

### Step G — Crop / fit / visible-area behavior

1. Upload the non-4:3 landscape test image and inspect the returned asset fields. Capture the geometry-related fields before changing anything: `rotation_cw`, `landscape_rect`, `portrait_rect`, `auto_landscape_rect`, `auto_portrait_rect`, `auto_landscape_16_10_rect`, `auto_portrait_4_5_rect`, `user_landscape_rect`, `user_portrait_rect`, `user_landscape_16_10_rect`, `user_portrait_4_5_rect`, plus width/height/orientation/exif_orientation and rendered URL fields. Record the **exact string format** of the rect fields (e.g. JSON/array/string/normalized coordinates) — the Java adapter needs this verbatim.
2. Observe how the frame renders the unprepared/default asset (does it crop/cover or fit/letterbox?). Take note of visible cropped regions with the test pattern.
3. Call `POST /assets/crop.json` with the fields the community client sends (`id`, `local_identifier`, `user_id`, `rotation_cw`, `user_landscape_16_10_rect`, `user_landscape_rect`, `user_portrait_4_5_rect`, `user_portrait_rect`) using values derived from the observed auto rects. Record request body, response asset, and resulting frame rendering.
4. For landscape: confirm the expected default behavior is **crop** (4:3 cover/crop centered or documented anchor). Determine what values produce the desired crop and whether unset/null falls back to auto.
5. For portrait: confirm how **fit** is achieved via the visible-area/crop mechanism (e.g. a rect that preserves full portrait height rather than center-cropping to a narrow strip, or letterbox/rotation). Record exactly which fields/values yield fit on the real 4:3 Aspen, and how long rendering takes.
6. Also record `rotation_cw` behavior and whether the frame applies orientation/rotation independently; note if crop values are per aspect ratio (16:10 vs 4:3) and whether the Aspen uses the generic `*_rect` or a specific aspect-ratio rect.
7. Clean up the test assets after recording (Step F), then re-verify frame state.

## 6. Request/response details to capture for the Java adapter

For each call below, record method, full path (base URL + version), query params, redacted headers, request body example, status code, response envelope keys/example (redacted), and retry/error behavior. Use the table in the results file.

- `POST /login.json`
- `GET /frames.json`
- `GET /frames/{frame_id}.json`
- `GET /frames/{frame_id}/assets.json` (params `limit`, `cursor`, `filter`; default vs `filter=all`; response `assets`, `asset_settings`, `next_page_cursor`, counts)
- `GET /assets/asset_for_local_identifier.json?local_identifier=...`
- `POST /frames/{frame_id}/select_asset.json`
- `POST /frames/{frame_id}/exclude_asset` (note: no `.json` suffix in community fork)
- `POST /frames/{frame_id}/remove_asset.json`
- `PUT /assets/batch_update.json`
- `POST /assets/update_taken_at_date.json`
- `POST /assets/crop.json`
- Optional: `DELETE /assets/{id}.json`, `POST /assets/destroy_by_local_identifier.json`, `POST /frames/{frame_id}/goto.json` (out of scope for v1; record only if encountered)
- AWS Cognito `GetId` and `GetCredentialsForIdentity`: pool ID, region, request/response shape, credential expiry/refresh behavior (redact all credential values).
- S3 `PutObject`: bucket, region, key format, headers, body constraints, response/ETag.
- SQS queue usage: whether required, queue URL source (`frame_queue_url` vs `client_queue_url` vs old hard-coded value), message shape, and whether skipping it breaks upload.

Also record:
- Exact auth headers and default headers (`x-token-auth`, `x-user-id`, user-agent, content-type, accept-language, cache-control), HTTP version (HTTP/2?).
- Error envelope shapes for HTTP 4xx/5xx and HTTP-200-with-`error` responses (login, select_asset, batch_update, remove_asset, crop).
- Rate-limit observations: HTTP 429/475, `Retry-After` header, lockout behavior, whether writes fail with 401 while reads work, any delays/time-of-day effects (without deliberately provoking lockout).
- Client-identity observations: whether stale user-agent/shared all-zero device ID affects writes; record the device identifier handling (masked) and user-agent string used.
- Any timestamp/date/timezone/granularity quirks.

## 7. Spec assumptions to confirm or refute

Tick each in the results file and record any deviation; these drive the Java adapter implementation.

| # | Spec assumption | Expected detail from community baseline | How to test |
| --- | --- | --- | --- |
| A1 | Unofficial API base/version and transport | `https://api.pushd.com/v5`, JSON, HTTP/2; headers `x-token-auth`, `x-user-id`, user-agent | Step A/B, capture |
| A2 | Login/session flow | `POST /login.json` returns `result.current_user.id` + `auth_token`; pre-provisioned token works via headers without password | Step B |
| A3 | Frame selection safety is app-level | API does not enforce allowlist; sidecar must check exact `AURA_FRAME_ID` against `/frames.json` | Step A |
| A4 | Upload sequence | `select_asset` (associate local_identifier to frame) → S3 upload via Cognito temp creds → `batch_update` metadata; verify whether SQS polling is needed | Step C |
| A5 | Cognito/S3 upload | Cognito identity pool in `us-east-1`, `GetId`/`GetCredentialsForIdentity`; S3 bucket `images.senseapp.co`; UUID key | Step C |
| A6 | MD5 encoding | `md5_hash` is base64 of raw MD5 digest of uploaded bytes, not hex | Step C |
| A7 | `batch_update` fields and `selected` flag | Asset-level `selected` vs per-frame `asset_settings.selected`; fields `data_uti`, `file_name`, `height`, `width`, `local_identifier`, `md5_hash`, `taken_at`, `upload_priority`, `selected`; `successes[].local_identifier` attribution | Step C/E |
| A8 | Upload constraints / preparation | JPEG/PNG/TIFF ≤ 9.5 MB; sidecar prepares ≤ 2048 px long edge, sRGB, EXIF rotation baked, quality 90→60; confirm what Aura accepts/rejects and whether metadata is ignored | Steps C/G |
| A9 | Capture date via explicit `taken_at` | Aura ignores EXIF date for display and uses explicit `taken_at` (format with fractional seconds `Z`); `update_taken_at_date` works for correction | Step D |
| A10 | Idempotency via `local_identifier` | Re-upload with same deterministic `local_identifier` updates/reuses asset instead of creating duplicate; `get_asset_by_local_identifier` finds it | Step E |
| A11 | Presentation/crop-fit mechanism | Landscape defaults to crop, portrait to fit via observable visible-area/crop rect fields (`user_landscape_rect`, `user_portrait_rect`, aspect-specific rects, `rotation_cw`) and `/assets/crop.json` | Step G |
| A12 | Removal semantics / cleanup safety | `remove_asset` disassociates from frame only, returns `number_failed`; does not bulk delete or remove untracked content; distinguish from `exclude_asset` and account-level delete | Step F |
| A13 | Auth failure and rate limiting | 401 on bad/revoked token produces clear failure (no silent retry loop); observe 429/5xx/network retry behavior; upstream notes 401 write anti-abuse trip and HTTP 475 lockout (`Retry-After`?) | Step B/C/F notes |
| A14 | No forced display in v1 | Upload makes photo available without calling `goto`; frame rotation/own schedule controls display | Step C |
| A15 | Error/response shapes and drift | `{"error": ...}`/`{"message": ...}` envelopes; `successes` may be partial; frame `total_asset_count` vs `frame.num_assets`; hidden assets require `filter=all` | All steps |

## 8. Results recording and completion checklist

1. Copy/fill [`docs/spikes/aura-spike-results.md`](aura-spike-results.md) (or fill it in place) with operator, date, baseline version, test images, pass/fail per test, evidence paths, and deviations.
2. Ensure every recorded artifact is redacted and contains no secrets. Keep raw captures out of git.
3. Remove all test assets created during the spike from the allowlisted frame; verify frame asset count/listing returns to the pre-spike baseline (or document any leftover test asset precisely).
4. Clean up scratch credentials/logs (`logs/`, `~/.config/pushframe/` if used with a test config, proxy certs).
5. Open/update the adapter ticket (or comment on #24) with any deviation that affects the Java adapter, especially endpoint/format/crop/idempotency findings.
6. This spike was executed by a human operator against the real Aspen on 2027-01-01 and is complete; see [`aura-spike-results.md`](aura-spike-results.md) for observed behavior and deviations. For any future re-run, update the results file and keep status pending until observations are recorded.

## 9. Provenance and references

- Parent spec: GitHub issue #20, sections *Testing Decisions*, *Further Notes*, and *Implementation Decisions*.
- Ticket: GitHub issue #24.
- Community baseline reviewed for expectations in this runbook:
  - `https://github.com/zmanowar/auraframes` — commit `b34abc9ad1affa08645a1366aeea5dd4a5b93d0c` (`README.md`, `auraframes/aura.py`, `client.py`, `api/*.py`, `aws/*.py`, `models/*.py`, `utils/dt.py`).
  - `https://github.com/coredmp95/pushframe` / PyPI `pushframe` 5.1.42 — maintained fork with added upload sync/CLI and documented upstream observations (used only as hypotheses; re-verify on the real frame).
- **No live calls, credentials, or frame interactions were performed while creating this document.**
