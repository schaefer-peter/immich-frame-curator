# Manual Aura Aspen spike — results and observations

- **Ticket:** [#24](https://github.com/schaefer-peter/immich-frame-curator/issues/24)
- **Parent spec:** [#20](https://github.com/schaefer-peter/immich-frame-curator/issues/20)
- **Status:** **COMPLETED — manually executed against a real Aura Frames Aspen on 2027-01-01.**
- **Runbook:** [`docs/spikes/aura-spike-runbook.md`](aura-spike-runbook.md)

> All values below are redacted observations. Secrets, tokens, cookies, emails, frame/user IDs and full S3 keys are omitted or masked. Raw captures/logs were kept outside the repository and deleted/scrubbed after the spike.

## 1. Spike metadata

| Field | Value |
| --- | --- |
| Status after run (PASS / PARTIAL / FAIL / BLOCKED) | **PASS** |
| Operator | Peter Schaefer (manual execution) |
| Date/time (UTC) | 2027-01-01, ~14:40–15:55 UTC |
| Repo commit under test (this doc + code) | Integration branch `schaefer-peter/spec-end-to-end-aura-frame-integration-curator-s` (runbook from #24; results branch based on `8292cc3`) |
| Community uploader used / commit or version | `pushframe==5.1.42` (PyPI; maintained fork of `zmanowar/auraframes`) |
| Python version / OS / network | Python 3.14.4 in Ubuntu WSL2, outbound internet |
| Frame model / firmware / display aspect ratio | Aura Frames Aspen (matting ASPEN, trim MATTEDCLAY); software `1.5.1354`, build `20261112.191305`; `display_aspect_ratio=landscape_4_3`, orientation `0`, `letterbox_style=image` |
| Explicit frame ID allowlist value (masked or full per sharing policy) | `23266498-****-****-****-4628ad49bf2a` |
| Allowlist check result (exact `AURA_FRAME_ID` matched in `/frames.json`) | PASS — exactly one frame matched; script aborted on mismatch |
| Test account email (masked) | `<redacted>` |
| Auth mode(s) tested (pre-provisioned user/token, email/password) | Email/password login via `pushframe config`; stored token resumed without password. Explicit env-provided token path not separately exercised (same headers). |
| Secrets redaction verified by (initials) | PS — no tokens/cookies/emails/full IDs committed |
| Evidence location (redacted only, not committed if sensitive) | Local scratch `/tmp/opencode/aura-spike` (deleted/scrubbed after completion) |

## 2. Test images

| Label | File name | Dimensions (W×H) | Orientation/EXIF | Explicit `taken_at` sent | Size (bytes) | SHA-256 | MD5 base64 | Notes |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Landscape test | `landscape-test.jpg` | 2048×1024 | no EXIF orientation/date | pushframe default (upload time `2027-01-01T14:48:49.693696Z`) | 74195 | `3ae941e0a3760d351d1b0e392859d5caa70d263cc02c9fa6453ba23f7e272f2d` | `oKz5c7TJSfD6AVhSIMYpVg==` | blue background, white border, red square bottom-right |
| Portrait test | `portrait-test.jpg` | 1024×2048 | no EXIF orientation/date | `2019-07-04T12:00:00.000000Z` | 74470 | `3cd024a96e4a99decd7453458926f62aa3aba819c5f4c46f13285997316edebd` | `0R400TCIQzeTsJDVDu9VWA==` | brown/orange background, white border |
| EXIF-control | `exif-control.jpg` | 2048×1024 | EXIF DateTimeOriginal `2010:01:01 00:00:00` | `2019-07-04T12:00:00.000000Z` | 75894 | `6cd74d8950273d96412646cc0edf3c14461074a780ce4313c4309fe6251bb262` | `0jx9IXyFXSBo4/6pk0+Psw==` | copy of landscape with EXIF date 2010 |
| Re-upload v2 | `exif-control-v2.jpg` | 2048×1024 | EXIF DateTimeOriginal `2010:01:01 00:00:00` | `2021-05-06T07:08:09.000000Z` | 72494 | `490c60a9d31a139ef4882c29762b7c6a3d7cfb2c2c205fc0c867b59b6d7d5433` | `qgpsJjH5YyH8ns/7zt4akw==` | same `local_identifier` as EXIF-control; green marker added |

## 3. Pre-spike baseline

| Field | Value |
| --- | --- |
| Frame asset count before spike | 550 via `filter=all` listing; `frame.num_assets` reported 282 (stale/denormalized) |
| Existing asset IDs/MD5s snapshot (redacted or stored locally) | Stored locally in scratch baseline; not committed |
| Frame app/slideshow state notes | Frame in normal slideshow; `letterbox_style=image`, `display_aspect_ratio=landscape_4_3`; `frame_queue_url=null`, `client_queue_url` present |

## 4. Test case results

Use `PASS`, `FAIL`, `PARTIAL`, `BLOCKED`, or `NOT RUN` for each result.

### T1 — Login and token

| Field | Value |
| --- | --- |
| Result | **PASS (with note)** |
| Expected | `POST /login.json` returns `result.current_user.id` + `auth_token`; `x-token-auth`/`x-user-id` headers authenticate later reads; pre-provisioned token works without password |
| Observed | `pushframe config` login succeeded and stored `email`, `auth_token`, `user_id`; later commands resumed the stored token without password. |
| Status/error shapes (redacted) | Login success handled by pushframe; raw login response not captured. |
| Evidence (redacted) | `pushframe status` showed logged-in account and 1 frame. |
| Deviations/notes | Explicit env-provided `AURA_USER_ID`/`AURA_AUTH_TOKEN` path not separately exercised; stored token resume uses the same `x-token-auth`/`x-user-id` headers. |

### T2 — Frame allowlist and read-only preflight

| Field | Value |
| --- | --- |
| Result | **PASS** |
| Expected | Exact `AURA_FRAME_ID` present in `/frames.json`; script aborts on mismatch; frame metadata and asset listing captured |
| Observed | `/frames.json` returned 1 frame; exact allowlist ID matched; scripts aborted on mismatch. `frames.json` keys: `frames`, `user_pending_tokens`. `frame.json` keys: `frame`, `preview`. |
| Asset listing response keys / hidden-asset behavior | `assets.json` keys: `assets`, `asset_settings`, `users`. `filter=all` returned 550 assets / 550 `asset_settings` / `next_page_cursor=null`; default (no filter) returned 289 assets / 289 `asset_settings`. Default omits hidden assets. |
| `selected` on asset vs `asset_settings` observation | First listed asset: asset-level `selected=true`, `asset_settings.selected=true`, `hidden=false`. |
| Deviations/notes | `frame.num_assets` reported 282 (baseline) / 285 (later) while actual `filter=all` count was 550; `total_asset_count` was `null`. Use the asset listing count, not `num_assets`. |

### T3 — Upload happy path

| Field | Value |
| --- | --- |
| Result | **PASS** |
| Expected | `select_asset` → S3 upload (Cognito temp creds, bucket/region) → `batch_update`; asset visible on frame and in listing; MD5 base64 matches |
| Upload request sequence + timings | `POST /frames/{id}/select_asset.json` → `S3 PutObject` → `PUT /assets/batch_update.json`; targeted uploads succeeded without SQS polling. First pushframe upload waited ~160 s in client-side write-budget pacing, then completed. |
| `select_asset` response | `{"number_failed": 0}` (observed via pushframe log). |
| Cognito/S3 details observed (pool, bucket, key, ETag; redact creds) | pushframe defaults used: Cognito upload pool `us-east-1:b92826c0-8274-43db-abff-136977c13598`, region `us-east-1`, bucket `images.senseapp.co`, key `<uuid>.jpg`; raw credential/ETag shapes not captured. |
| MD5 base64 sent / observed server `md5_hash` | Sent `oKz5c7TJSfD6AVhSIMYpVg==` / server returned same; second upload `0jx9IXyFXSBo4/6pk0+Psw==` / same. |
| `batch_update` response (`ids`, `successes`, errors) | `ids` and `successes` contained the created asset ID + `local_identifier`; `unacknowledged=[]`; no error envelope. |
| Created sink asset ID (redacted/masked as needed) | `01a2d1b9-…` (first landscape), `01a2d1bc-…` (EXIF-control), `01a2d1c6-…` (portrait) |
| SQS poll needed? (yes/no/unknown) | **No** — targeted uploads succeeded without SQS polling; `frame_queue_url=null`, `client_queue_url` present. |
| Time until visible on frame | Appeared on frame; exact first-render timing not measured. |
| Deviations/notes | `batch_update` accepted `data_uti=public.jpeg`, `favorite=false`, `file_name=<uuid>.jpg`, `height`, `width`, `local_identifier`, `md5_hash`, `modified_at=null`, `orientation=1`, `selected=true`, `taken_at`, `upload_priority=0`. |

### T4 — `taken_at` and EXIF independence

| Field | Value |
| --- | --- |
| Result | **PASS** |
| Expected | Explicit `taken_at` drives displayed capture date; EXIF date/orientation is ignored for dating (note any location-EXIF behavior separately) |
| `taken_at` format accepted | Sent `2019-07-04T12:00:00.000000Z`; API returned `2019-07-04T12:00:00.000Z` (millisecond precision). |
| Returned `taken_at` / `taken_at_granularity` | `2019-07-04T12:00:00.000Z`; `taken_at_granularity=null`. |
| Date displayed in app/frame | Explicit `taken_at` was accepted; EXIF-control image had EXIF DateTimeOriginal `2010:01:01 00:00:00` and was returned as `2019-07-04T12:00:00.000Z`. |
| EXIF-control result | Explicit `taken_at` wins over EXIF date. |
| `update_taken_at_date` request/response/effect | Request `POST /assets/update_taken_at_date.json` with `taken_at=2020-02-03T04:05:06.000000Z` succeeded; refetch returned `2020-02-03T04:05:06.000Z`. Response wrapper is `{"asset": {...}, "analytics_optout": false}`; pushframe 5.1.42 failed to parse it (bug), but the server applied the update. |
| Deviations/notes | Java adapter must unwrap `asset` from `update_taken_at_date` response. |

### T5 — Idempotent re-upload via `local_identifier`

| Field | Value |
| --- | --- |
| Result | **PASS (with caveat)** |
| Expected | Same `local_identifier` re-upload updates/reuses existing Aura asset instead of creating duplicate |
| Same asset `id` after re-upload? | **Yes** — `01a2d1bc-…` before and after. |
| Frame asset count before/after | 552 / 552 (no duplicate). |
| `get_asset_by_local_identifier` result | Found the same asset; `file_name` and `md5_hash` updated. |
| Old/new `file_name`/`md5_hash` behavior | `file_name` changed `86c710c3-…jpg` → `3ccc975d-…jpg`; `md5_hash` changed `0jx9IXyFXSBo4/6pk0+Psw==` → `qgpsJjH5YyH8ns/7zt4akw==`. |
| Per-frame visibility preserved? | `selected=true` before and after. |
| Duplicate/orphan behavior observed | No duplicate asset; old S3 object behavior not observable (bucket write-only). |
| Deviations/notes | Re-upload did **not** update `taken_at`: sent `2021-05-06T07:08:09.000000Z`, returned `2020-02-03T04:05:06.000Z` (previous value). Adapter should call `update_taken_at_date` separately if capture date must change on re-upload. |

### T6 — Removal

| Field | Value |
| --- | --- |
| Result | **PASS** |
| Expected | `remove_asset` disassociates only the tracked test asset from frame; returns `number_failed`; account-level/S3 behavior recorded; no bulk delete |
| Endpoint/body/response | `POST /frames/{id}/remove_asset.json` with `{"assets":[{"asset_local_identifier":"<local_identifier>"}]}`; response `number_failed=0`. |
| Frame listing/count after removal | 552 → 551; asset absent from `filter=all` listing. |
| Still found by local_identifier lookup? | Yes — same asset ID; `file_name=null`, `md5_hash` retained, `selected=true`. |
| S3/account-level retention observed | Asset remains account-wide with cleared `file_name`; S3 object not deleted/observable. |
| `exclude_asset` / `select_asset` / delete distinction | `remove_asset` disassociates from frame only; `exclude_asset`/`select_asset` and account-level delete were not exercised in this spike. |
| Frame state restored to baseline? | Yes — after cleanup, frame count returned to 550 and no test assets remained on frame. |
| Deviations/notes | None for removal; account-level test assets remain disassociated with `file_name=null` (documented, not hard-deleted). |

### T7 — Crop / fit / visible-area behavior

| Field | Value |
| --- | --- |
| Result | **PASS** |
| Expected | Landscape defaults to crop and portrait to fit via the visible-area/crop mechanism; exact rect field format and `/assets/crop.json` behavior captured |
| Geometry fields before/after (exact values/formats) | Before: all `landscape_rect`, `portrait_rect`, `auto_*_rect`, `user_*_rect` were `null`; `rotation_cw=0`; portrait `orientation=1`, `exif_orientation=3`; landscape `orientation=1`, `exif_orientation=1`. After `crop.json` on portrait with `rect=0,0,1024,2048`: all four `user_*_rect` fields returned `0,0,1024,2048`; `landscape_rect`/`portrait_rect`/`auto_*_rect` remained `null`. |
| Landscape default rendering + crop values | Landscape displayed cropped by default (right side cut; bottom-right red marker not visible); no user rects needed. |
| Portrait fit mechanism + values | `POST /assets/crop.json` with `user_landscape_rect`, `user_portrait_rect`, `user_landscape_16_10_rect`, `user_portrait_4_5_rect` all set to `0,0,1024,2048` (full image) made the complete portrait visible and upright. |
| `rotation_cw` behavior | `rotation_cw=0`; image displayed upright. |
| Response from `/assets/crop.json` | Returned asset with the four `user_*_rect` values set; no error envelope. |
| Time until frame renders change | Not measured precisely; change was visible when checked after the step. |
| Deviations/notes | Rect string format is `"x,y,width,height"`-style four comma-separated integers (`0,0,<width>,<height>` for full image). `auto_*_rect` fields were `null` for both test assets. Portrait `exif_orientation` was `3` despite no EXIF orientation tag; image still displayed upright. |

### T8 — Auth failure, rate limits, and error envelopes (record only what is observed safely)

| Field | Value |
| --- | --- |
| Result | **PARTIAL** |
| Expected | 401 produces clear failure without silent retry loop; 429/475/5xx/network error shapes and `Retry-After` (if any) recorded; no deliberate lockout provoked |
| Invalid-token response observed (if safely tested once) | Not tested (no deliberate lockout). |
| Error envelope shapes captured | `update_taken_at_date` success wrapper `{"asset": {...}, "analytics_optout": false}`; no 4xx/5xx error envelope observed. |
| Rate-limit/anti-abuse observations | No 401/475/429 observed. Client-side write-budget pacing was observed (~160 s wait before first upload chunk; 2 tokens for `select_asset` + `batch_update`). |
| Client-identity notes (user-agent/device ID, masked) | pushframe 5.1.42 provisioned a unique `DEVICE_IDENTIFIER`; default user agent `Aura/4.7.4271 (Android 36; Client)`; exact device ID not committed. |
| Deviations/notes | 401/475/429 behavior remains unverified; rely on pushframe/community notes and implement conservative retry/backoff. Follow-up manual verification plan/checklist for #41: [`aura-error-token-verification.md`](aura-error-token-verification.md) (**PENDING — not yet run**). |

## 5. Request/response capture matrix for the Java adapter

Record redacted shapes/examples. Do not paste secrets or raw tokens.

| Endpoint / operation | Method + path (incl. version) | Request shape (redacted) | Status + response shape (redacted) | Notes / deviations |
| --- | --- | --- | --- | --- |
| Login | `POST /login.json` | `{user:{email,password}, locale, app_identifier, identifier_for_vendor, client_device_id}` (handled by pushframe) | Success; `current_user.id` + `auth_token` stored (not captured raw) | Stored token resumed without password |
| List frames | `GET /frames.json` | none | Keys: `frames`, `user_pending_tokens`; 1 frame | Allowlist checked exact ID |
| Get frame | `GET /frames/{frame_id}.json` | none | Keys: `frame`, `preview`; `frame.num_assets` stale (282/285 vs 550 actual); `total_asset_count` absent/null | Use asset listing count |
| List frame assets (default + `filter=all`) | `GET /frames/{frame_id}/assets.json?limit=1000[&filter=all]` | query `limit`, `filter` | Keys: `assets`, `asset_settings`, `users`; `filter=all` 550/550, `next_page_cursor=null`; default 289/289 | Default omits hidden assets; use `filter=all` |
| Get asset by `local_identifier` | `GET /assets/asset_for_local_identifier.json?local_identifier=...` | query `local_identifier` | Returns asset; after removal `file_name=null`, `md5_hash` retained, `selected=true` | Still resolves after frame removal |
| Select asset | `POST /frames/{frame_id}/select_asset.json` | `{"assets":[{"asset_local_identifier":"<uuid>"}]}` | `{"number_failed": 0}` | No SQS poll needed |
| Batch update | `PUT /assets/batch_update.json` | `{"assets":[{data_uti,favorite,file_name,height,local_identifier,location,md5_hash,modified_at,orientation,selected,taken_at,upload_priority,width}]}` | `ids`, `successes` (id + local_identifier), `unacknowledged=[]` | `data_uti=public.jpeg`, `selected=true`, `md5_hash` base64 |
| Update taken_at date | `POST /assets/update_taken_at_date.json` | `{taken_at, taken_at_granularity, id}` | Wrapper `{"asset": {...}, "analytics_optout": false}`; update applied | pushframe 5.1.42 parse bug; adapter must unwrap `asset` |
| Crop asset | `POST /assets/crop.json` | `{id, local_identifier, user_id, rotation_cw, user_landscape_16_10_rect, user_landscape_rect, user_portrait_4_5_rect, user_portrait_rect}` | Returned asset with `user_*_rect=0,0,1024,2048`; no error | Full-image rect yields portrait fit; landscape default crops |
| Remove asset | `POST /frames/{frame_id}/remove_asset.json` | `{"assets":[{"asset_local_identifier":"<uuid>"}]}` | `{"number_failed": 0}` | Frame count decremented; asset remains account-wide with `file_name=null` |
| Exclude asset (if tested) | `POST /frames/{frame_id}/exclude_asset` (no `.json`) | not tested | not tested | Not exercised in spike |
| Cognito `GetId` / `GetCredentialsForIdentity` | AWS Cognito Identity `us-east-1` | handled by pushframe S3Client | Upload succeeded; raw shapes not captured | Pool `us-east-1:b92826c0-8274-43db-abff-136977c13598` |
| S3 `PutObject` | S3 `PutObject` | bucket `images.senseapp.co`, region `us-east-1`, key `<uuid>.jpg`, JPEG bytes | Upload succeeded; ETag not captured | Write-only bucket; old objects not observable |
| SQS poll (if used) | not used | none | n/a | Targeted uploads succeeded without SQS |

Additional adapter-relevant observations:

- Base URL/version/HTTP version: `https://api.pushd.com/v5`; HTTP version not separately captured.
- Default headers / auth headers (names only; values redacted): `x-token-auth`, `x-user-id`, `content-type: application/json; charset=utf-8`, `accept-language: en-US` (pushframe defaults).
- `data_uti` values observed: `public.jpeg`.
- Date/time format details and timezone behavior: sent microseconds `...000000Z`; returned milliseconds `...000Z`; explicit `taken_at` wins over EXIF.
- Partial `successes` / per-item attribution behavior: `successes` entries carry `id` + `local_identifier`; `unacknowledged` empty in all observed uploads.
- Error envelope and HTTP status mapping: no 4xx/5xx error observed; `update_taken_at_date` success wrapper captured.
- Retry/backoff/rate-limit behavior: no 401/475/429 observed; client-side write-budget pacing ~160 s before first upload chunk.

## 6. Spec assumption confirmation

| # | Assumption | Confirmed? (YES/NO/PARTIAL/UNVERIFIED) | Observed reality | Adapter impact |
| --- | --- | --- | --- | --- |
| A1 | API base/version `https://api.pushd.com/v5`, JSON/HTTP2, auth headers | PARTIAL | Base/version and auth headers confirmed via successful calls; HTTP/2 not separately captured | Use JSON over HTTPS; keep HTTP client configurable |
| A2 | Login returns id/auth_token; pre-provisioned token works without password | PARTIAL | Login via pushframe succeeded; stored token resumed without password; explicit env token path not separately exercised | Support token primary; optional password login |
| A3 | Frame allowlist enforced by our code (not API) | YES | Scripts checked exact frame ID against `/frames.json` and aborted on mismatch | Keep mandatory allowlist |
| A4 | Upload flow `select_asset` → S3 → `batch_update`; SQS optional/required | YES | Flow succeeded; targeted uploads succeeded without SQS polling | SQS not required for upload |
| A5 | Cognito pool + S3 bucket/region/key upload | YES (shapes partial) | pushframe defaults worked; raw Cognito/S3 shapes not captured | Use AWS SDK/HTTP equivalent with same pool/bucket/region |
| A6 | `md5_hash` = base64 of raw MD5 digest | YES | Sent and returned identical base64 MD5 values | Compute base64 raw MD5 of uploaded bytes |
| A7 | `batch_update` fields and `selected` flag semantics | YES | Fields accepted; `selected=true`; `asset_settings.selected=true`, `hidden=false` | Send documented fields; treat `successes` as per-item truth |
| A8 | Image preparation constraints (≤ 2048 px, JPEG sRGB, ≤ 9.5 MB) | PARTIAL | 2048×1024 and 1024×2048 JPEGs accepted; exact rejection thresholds not probed | Keep 2048 px/sRGB/<9.5 MB preparation |
| A9 | Explicit `taken_at` controls date; EXIF not relied upon | YES | EXIF 2010 ignored; explicit 2019 returned; update endpoint works | Send explicit `taken_at`; unwrap update response |
| A10 | Idempotent update via same `local_identifier` | YES (caveat) | Same asset ID, count unchanged, file_name/md5 updated; `taken_at` not updated on re-upload | Call `update_taken_at_date` separately if date changes |
| A11 | Landscape crop / portrait fit via visible-area/crop mechanism | YES | Landscape default cropped; portrait fit via full-image `user_*_rect=0,0,w,h` | Implement configurable crop/fit; full rect for fit |
| A12 | `remove_asset` disassociates tracked asset only; safe cleanup | YES | Count 552→551; asset absent from frame; still found with `file_name=null` | Cleanup via `remove_asset`; keep tracking |
| A13 | 401 clear failure; 429/5xx retry; anti-abuse/475 behavior | UNVERIFIED/PARTIAL | No 401/475/429 observed; client-side pacing observed | Implement conservative retry/backoff; do not loop on 401 |
| A14 | No forced `goto`/show-first needed in v1 | YES | Uploaded assets appeared without `goto` | Do not call `goto` in v1 |
| A15 | Error/response shapes and drift (`num_assets`, `filter=all`) | YES | `num_assets` stale (282/285 vs 550); default listing 289 vs `filter=all` 550; response keys captured | Use `filter=all` and listing count; tolerate wrappers |

## 7. Deviations from spec assumptions (for the adapter ticket)

Record every deviation, even minor ones. If none were found, state "None observed" only after execution.

| ID | Spec assumption affected | Expected | Observed | Impact / required adapter change | Follow-up ticket/comment |
| --- | --- | --- | --- | --- | --- |
| D1 | A9 / update_taken_at_date | Response is an Asset object | Response wrapper `{"asset": {...}, "analytics_optout": false}`; pushframe 5.1.42 fails to parse | Java adapter must unwrap `asset` | Comment on #29 / #24 |
| D2 | A10 / idempotent re-upload | Re-upload updates all metadata | Same asset ID and file_name/md5 updated, but `taken_at` stayed at previous value | Call `update_taken_at_date` separately when capture date must change | Comment on #29 / #30 |
| D3 | A15 / frame counts | `frame.num_assets` matches actual count | `num_assets` 282/285 vs actual 550; `total_asset_count` null | Use asset listing count, not `num_assets` | Comment on #29 / #30 |
| D4 | A15 / asset listing | Default listing returns all assets | Default 289 vs `filter=all` 550 | Always use `filter=all` for inventory/cleanup/idempotency | Comment on #29 / #30 |
| D5 | A11 / crop-fit | Auto rects available | All `auto_*_rect` and `landscape_rect`/`portrait_rect` null; user rects accepted via `crop.json` | Use `user_*_rect` full-image `0,0,w,h` for fit; rely on default crop for landscape | Comment on #31 |
| D6 | A8/A11 / orientation | EXIF orientation drives rotation | Portrait returned `exif_orientation=3` despite no EXIF orientation tag; `rotation_cw=0`; image upright | Do not rely on `exif_orientation`; bake rotation in prepared JPEG and send `rotation_cw=0` | Comment on #31 |
| D7 | A4 / SQS | SQS poll may be required | Targeted uploads succeeded without SQS polling | SQS not required in v1 | Comment on #29 |
| D8 | A13 / rate limits | Error shapes captured | No 401/475/429 observed; client-side write-budget pacing ~160 s | Keep conservative sequential upload/backoff; do not loop on 401 | Comment on #30 |

## 8. Cleanup verification

| Check | Result |
| --- | --- |
| All test assets created during spike listed by sink asset ID / local_identifier | Yes — three test assets: `01a2d1b9-…`, `01a2d1bc-…`, `01a2d1c6-…` |
| Test assets removed from allowlisted frame | Yes — `remove_asset` returned `number_failed=0` for all; frame count 552 → 550 |
| Frame asset count restored / leftover documented | Restored to 550; no test assets on frame |
| Account-level/S3 leftover test data documented | Three test assets remain account-wide disassociated with `file_name=null`; S3 objects not deleted/observable |
| Raw logs/captures/credentials removed or scrubbed | Scratch config/logs/captures to be deleted after results commit; no raw secrets committed |
| Evidence contains no secrets (operator initials) | PS — frame/user IDs, emails, S3 keys masked; no tokens/cookies committed |
