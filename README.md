# Immich Frame Curator

Seasonal photo curator for Immich that stages a batch and hands it to a one-shot
`aura-sync-sidecar` for delivery to an Aura Frames Aspen (1600×1200, 4:3). Both
applications run as one-shot jobs orchestrated by a NAS cron wrapper; there is no
long-running daemon or watcher.

See [docs/adr/0002-aura-integration.md](docs/adr/0002-aura-integration.md) for the
integration design, [GLOSSARY.md](GLOSSARY.md) for vocabulary,
[docs/spikes/aura-spike-results.md](docs/spikes/aura-spike-results.md) for the
completed manual Aura Aspen spike results and adapter deviations (D1-D8), and
[docs/spikes/aura-spike-runbook.md](docs/spikes/aura-spike-runbook.md) for the
spike runbook.

## Requirements

- JDK 21
- Gradle wrapper included (`./gradlew`)
- Docker + Docker Compose for the NAS deployment (images target `linux/amd64`)
- Immich server **2.5.0 or later** (the curator relies on asset `width`/`height`
  fields added in 2.5.0; on older servers every photo lacks dimensions, is skipped,
  and no batch is selected)

## Repository layout

| Path | Purpose |
| --- | --- |
| `manifest/` | Shared manifest v1 and batch-result contracts/validators |
| `curator/` | Reads Immich metadata, downloads originals, stages batches, writes manifests, reconciles results |
| `aura-sync-sidecar/` | Validates manifests, prepares JPEGs, uploads via `UploadPort`, writes per-batch results, cleans up tracked assets |
| `scripts/run-curation.sh` | NAS one-shot orchestration wrapper |
| `scripts/test-run-curation.sh` | Automated wrapper tests with fake curator/sidecar commands |
| `scripts/check-config-parity.py` | Repo-wide config-default parity checker |
| `scripts/test-config-parity.sh` | Config parity checker tests including drift/negative cases |
| `scripts/verify-e2e.sh` | Fixture-based sidecar dry-run/manual-export end-to-end verification |
| `docker-compose.yml` | One-shot `curator` and `sidecar` services with shared volumes |
| `.github/workflows/` | CI tests/image checks, GHCR publishing, and opt-in AI review workflows |

## Build and test

```bash
# Run tests
./gradlew test

# Static analysis and tests used by CI
./gradlew test checkstyleMain checkstyleTest spotbugsMain --no-daemon

# Build Quarkus application jars
./gradlew :curator:quarkusBuild --no-daemon
./gradlew :aura-sync-sidecar:quarkusBuild --no-daemon

# Artifacts
#   curator/build/quarkus-app/quarkus-run.jar
#   aura-sync-sidecar/build/quarkus-app/quarkus-run.jar

# Run a single dry-run curation pass from the built curator jar
java -jar curator/build/quarkus-app/quarkus-run.jar --dry-run

# Wrapper tests (no Docker, Immich or Aura needed)
bash scripts/test-run-curation.sh

# Config-default parity check and its negative tests
python3 scripts/check-config-parity.py
bash scripts/test-config-parity.sh

# Fixture-based sidecar end-to-end verification (no live Immich/Aura)
bash scripts/verify-e2e.sh
```

Quarkus dev mode: `./gradlew :curator:quarkusDev` (or the sidecar equivalent).

`verify-e2e.sh` builds the sidecar jar (set `SKIP_BUILD=1` to reuse an existing
build), creates a temporary schema-v1 manifest and staged JPEG, and checks:

- `SIDECAR_ADAPTER=dry-run`: exit `0`, marked per-batch result (`dryRun=true`, `cleanupStatus=skipped`)
  and no sidecar state or export files; a subsequent real adapter run on the same batch still uploads.
- `SIDECAR_ADAPTER=manual-export`: exit `0`, prepared JPEG plus `result.json` in the export volume.
- Operator-readable outputs (`0644`) for results and exports; token cache stays `0600`.
- A discarded batch with missing staged files short-circuits to exit `0` before manifest validation.
- Missing/unknown adapter and `aura-api` with missing credentials: exit `1` with no fallback export.

This verification runs with synthetic fixture data only; it does not exercise live
Immich or Aura. The manual spike against a real Aspen was completed on 2027-01-01;
its observed behavior and deviations are recorded in
[docs/spikes/aura-spike-results.md](docs/spikes/aura-spike-results.md). Automated
tests and this script remain fixture/fake-only and make no live Aura calls. The spike
did not observe 401/475/429 error response shapes (T8), so those paths remain based
on conservative community observations.

## AI code review

Local dedicated-model review is the primary review gate. GitHub AI review is
opt-in only and never runs automatically on pull request events. Start it for a
pull request by one of:

- Commenting `/ai-review` (case-insensitive), optionally followed by a single
  space and arguments (for example `/ai-review focus on concurrency`). The
  workflow and script enforce the same contract: exact `/ai-review` or
  `/ai-review <arguments>`; newline/tab separators, leading whitespace, and
  similar commands such as `/ai-reviewer` are ignored. Only `OWNER`, `MEMBER`,
  or `COLLABORATOR` comments trigger it (`MEMBER` does not necessarily imply
  repository write access).
- Adding the `ai-review` label to a non-draft pull request whose head branch is
  in this repository (fork and Dependabot pull requests are skipped on this
  path). Re-running via the label requires removing the `ai-review` label and
  adding it again, since the workflow only listens for the `labeled` event.
- Running the `AI Code Review` workflow manually from the Actions tab with the
  required `pr_number` input.

The comment and manual `workflow_dispatch` paths intentionally may review fork
and Dependabot pull requests when triggered by an authorized user; only the
label path excludes them. The workflow always checks out `.github/scripts` from
the base/default branch only, so no pull request code is executed, and it
updates one marked PR comment rather than posting a new comment on every run
(comment lookup is paginated so busy pull requests do not get duplicate marked
comments). It uses least-privilege permissions: `contents: read` and
`pull-requests: write` (enough to read PR metadata/diff and post or update the
review comment without `contents: write` or `issues: write`). Concurrency is
scoped to the `review` job so unrelated comments or labels do not cancel an
active review.

Binary and generated files are filtered out. The remaining diff is split into
file-boundary chunks of at most `MAX_DIFF_CHARS` (default `80000`); chunks
continued from an oversized file start with an explicit continuation marker and
repeat the file header and current hunk header (the `@@` line numbers refer to
the original file positions, and the prompt tells the model so), and that
context counts against the chunk limit (a limit too small to fit the context
fails clearly). Every chunk up to `MAX_REVIEW_CHUNKS` (default `15`, about 1.2M
characters at the default chunk size) is reviewed without silent truncation.
If a diff exceeds that cap, the comment is explicitly marked as a partial
review and states how many chunks/characters were not reviewed. Partial reviews
caused only by `MAX_REVIEW_CHUNKS` still exit 0; a partial review with any
failed, timed-out, or skipped chunk exits non-zero so the workflow is not
green. If an individual chunk fails, completed chunks are still published and
marked partial with the failed chunk indices listed; the PR comment shows only
a short safe status (for example `OpenRouter request failed (HTTP 401)` or
`unexpected review error`), while full provider/account diagnostics are written
to stderr and the workflow job summary. If the model stops at its token limit
(`finish_reason: length`), the chunk reply is treated as incomplete even when
some text was returned and is marked failed with the safe status `model
response hit token limit`, so no silently truncated chunk review is published
and the run exits non-zero. OpenRouter HTTP 401/402/403 failures are treated as
fatal and abort all remaining chunks immediately. An overall
`REVIEW_DEADLINE_SECONDS` deadline (default `3300`, under the 60-minute job
timeout) is checked before each chunk; once it expires, remaining chunks are
marked as timed out, completed chunks are published as a partial review, and
the run exits non-zero. If all chunks fail or publishing fails, the workflow
fails clearly without posting. The complete review is written to the workflow
job summary before comment lookup and publishing, so a lookup or publish
failure still leaves the full review in the summary. GitHub comment bodies are
limited to 65,536 characters; longer reviews are truncated in the PR comment
(closing any open Markdown code fence before the truncation notice and footer)
with a notice, and each chunk closes an open fence before the next chunk or
footer. The PR head SHA is always the live head verified around the diff fetch
(retrying once if the head moved; stale event payload SHAs are never used) so
the comment SHA matches the reviewed diff. Pull requests whose diff exceeds
GitHub's own diff API limits (300 files or 20,000 lines) cannot be fetched
through the diff media type; the workflow then fails with an actionable message
pointing to the local review instead. Required secret: `OPENROUTER_API_KEY`;
optional repository variables: `OPENROUTER_MODEL` (default
`anthropic/claude-haiku-5.5`), `OPENROUTER_MAX_TOKENS` (default
`8000`), `MAX_DIFF_CHARS`, `MAX_REVIEW_CHUNKS`, and `REVIEW_DEADLINE_SECONDS`.
Unset or empty variables use the defaults defined in `.github/scripts/ai_review.py`
(the workflow passes repository variables through without duplicating them).
The CI `scripts` job runs the review script unit tests:
`python3 -m unittest discover -s .github/scripts -p 'test_*.py'`.

## Container images

| Image | Target | Published from |
| --- | --- | --- |
| `ghcr.io/schaefer-peter/immich-frame-curator` | `linux/amd64` | `.github/workflows/publish-curator.yml` |
| `ghcr.io/schaefer-peter/aura-sync-sidecar` | `linux/amd64` | `.github/workflows/publish-sidecar.yml` |

Both publish workflows are gated on a successful CI run for `main` (`workflow_run`
completion of the `CI` workflow with conclusion `success` and push event, checking out
the CI commit's `head_sha`), can also be triggered by pushing a `v*` tag, and can be
triggered manually with `workflow_dispatch` on a chosen ref. They log in to GHCR with
`GITHUB_TOKEN` and push `sha-<short>` tags computed from that checked-out commit's SHA.
Pushing a `v*` tag additionally publishes a release tag equal to the git tag name (for
example `v1.2.3`); manual dispatches never publish release tags. `latest` is pushed only
for a successful `main` push CI `workflow_run` whose checked-out SHA is still the
current head of the default branch, so manual dispatches and tag pushes never tag
`latest` and re-running an older CI run cannot move `latest` backwards. Pull requests
never trigger image publishing; CI builds both images without pushing to validate the
Containerfiles.

### Cutting a tag-based image release

Tag a commit that has already passed CI on `main`, then push the tag:

```bash
git tag v1.2.3
git push origin v1.2.3
```

Tags matching `v*` trigger both publish workflows directly (tags without the `v`
prefix are ignored). Each workflow publishes the version tag derived from the git tag
(`v1.2.3` in this example) plus its `sha-<short>` tag, and leaves `latest` untouched.
Re-running the manual `workflow_dispatch` path still works and publishes only the
`sha-<short>` tag.

Local image builds from the repository root:

```bash
docker build --platform linux/amd64 -f curator/Containerfile.jvm -t immich-frame-curator .
docker build --platform linux/amd64 -f aura-sync-sidecar/Containerfile.jvm -t aura-sync-sidecar .
```

Both images run as non-root uid/gid `10001`, use a one-shot `java -jar` entrypoint,
and bake no secrets. The sidecar image defaults to `/staging`, `/state`, `/export`
via `SIDECAR_STAGING_DIR`, `SIDECAR_STATE_DIR`, `SIDECAR_EXPORT_DIR`; sidecar state is
`/state/sidecar/state.json`, the run lock is `/state/sidecar/run.lock`, the token cache
defaults to `/state/sidecar/aura-token.json`, and results are
`/state/results/<batchId>.json`. The curator image defaults to `/staging` and
`/state/curator/state.json`.

## Configuration

Curator defaults (from `curator/src/main/resources/application.properties`):

| Environment | Default | Purpose |
| --- | --- | --- |
| `IMMICH_BASE_URL` | `http://localhost:2283` | Immich server URL |
| `IMMICH_API_KEY` | unset | Read-only Immich API key (`x-api-key`) |
| `IMMICH_SEARCH_MAX_PAGES` | `100` | Safety cap for Immich metadata search pages |
| `IMMICH_DOWNLOAD_MAX_ATTEMPTS` | `3` | Attempts per original download |
| `IMMICH_DOWNLOAD_RETRY_DELAY_MS` | `500` | Delay between download retries |
| `CURATOR_STAGING_DIR` | `./staging` | Staging directory for batches and `manifest.json` |
| `CURATOR_STATE_FILE` | `./data/state.json` | Curator JSON state file |
| `CURATOR_SIDECAR_RESULTS_DIR` | unset | Sidecar results dir; when unset, a state file at `/state/curator/state.json` derives `/state/results`, otherwise `results` next to the state file |
| `CURATOR_STAGING_RETENTION` | `1` | Successful batch directories retained after a successful result (minimum `1`) |
| `CURATOR_DRY_RUN` | `true` | Default dry-run mode for curator runs |
| `CURATOR_TIMEZONE` | `UTC` | Timezone for same-day runs and fallback capture dates |
| `CURATOR_COOLDOWN_DAYS` | `30` | Days before a shown asset is eligible again |
| `CURATOR_DEDUP_WINDOW_MINUTES` | `10` | Burst/series grouping window (anchored at first shot) |
| `CURATOR_MAX_PER_SERIES` | `1` | Assets kept per burst group |
| `CURATOR_WINDOW_DAYS` | `14` | Seasonal day-of-year window around today |
| `CURATOR_BATCH_SIZE` | `30` | Maximum assets per curation batch |
| `CURATOR_MAX_PER_DAY` | `3` | Soft cap per capture day before backfill (`0` disables) |
| `CURATOR_MAX_PER_YEAR` | `10` | Soft cap per capture year before backfill (`0` disables) |
| `CURATOR_INCLUDE_FAVORITES_ONLY` | `false` | Restrict selection to favorites |
| `CURATOR_EXCLUDE_VIDEOS` | `true` | Exclude video assets |
| `CURATOR_EXCLUDE_SCREENSHOTS` | `true` | Exclude screenshot assets by filename |
| `CURATOR_EXCLUDED_EXTENSIONS` | `nef,cr2,cr3,arw,dng,rw2,orf,raf,pef,srw,3fr,ari,cap,cin,crw,dcr,erf,fff,iiq,k25,kdc,mrw,nrw,ori,raw,rwl,sr2,srf,x3f,heic,heif,hif,webp,avif,jxl,jp2,psd,svg` | Comma-separated filename extensions to exclude |
| `CURATOR_MIN_WIDTH` | `800` | Minimum width filter (portrait-aware) |
| `CURATOR_MIN_HEIGHT` | `600` | Minimum height filter (portrait-aware) |
| `CURATOR_PREFERRED_WIDTH` | `1600` | Preferred frame width (Aura Aspen: 1600 px) |
| `CURATOR_PREFERRED_HEIGHT` | `1200` | Preferred frame height (Aura Aspen: 1200 px) |
| `CURATOR_CLEANUP_POLICY` | `replace-tracked` | Manifest cleanup policy: `replace-tracked` (default) or `none` |

The sidecar decodes originals with Java ImageIO plus the TwelveMonkeys JPEG/TIFF
plugins, so the supported original formats are JPEG (`jpg`, `jpeg`, `jpe`, `jfif`,
`insp`, `mpo`), PNG, GIF, BMP, WBMP, and TIFF (`tif`, `tiff`). Other formats Immich
accepts that the sidecar cannot decode—HEIC/HEIF (`heic`, `heif`, `hif`), WebP
(`webp`), AVIF (`avif`), JXL (`jxl`), JPEG 2000 (`jp2`), Photoshop (`psd`), SVG
(`svg`), and camera RAW formats (`nef`, `cr2`,
`cr3`, `arw`, `dng`, `rw2`, `orf`, `raf`, `pef`, `srw`, `3fr`, `ari`, `cap`, `cin`,
`crw`, `dcr`, `erf`, `fff`, `iiq`, `k25`, `kdc`, `mrw`, `nrw`, `ori`, `raw`, `rwl`,
`sr2`, `srf`, `x3f`)—are excluded by default through `CURATOR_EXCLUDED_EXTENSIONS`;
re-enabling an extension the sidecar cannot decode will make that item fail
preparation and leave the batch partial until excluded or discarded. Assets with
missing or non-positive dimensions are excluded during selection, skipped defensively
during staging, and removed from pending uploads instead of failing the curation run.

CLI flags: `--dry-run` and `--discard-open-batch`.

Sidecar defaults (from `aura-sync-sidecar/src/main/resources/application.properties`):

| Environment | Default | Purpose |
| --- | --- | --- |
| `SIDECAR_STAGING_DIR` | `/staging` | Staging volume mount (read-only in the sidecar) |
| `SIDECAR_STATE_DIR` | `/state` | Writable state volume (`sidecar/state.json`, `sidecar/run.lock`, `sidecar/aura-token.json`, `results/`) |
| `SIDECAR_EXPORT_DIR` | `/export` | Writable manual-export volume |
| `SIDECAR_ADAPTER` | unset | **Required explicitly**: `aura-api`, `manual-export`, or `dry-run` |
| `SIDECAR_UPLOAD_DELAY_BETWEEN_ASSETS_MS` | `2000` | Sequential delay between uploads and between cleanup `remove_asset` calls |
| `SIDECAR_UPLOAD_MAX_ATTEMPTS` | `3` | Attempts per item on retryable failure |
| `SIDECAR_UPLOAD_RETRY_BACKOFF_MS` | `2000,4000` | Retry backoff delays in milliseconds per retry; with default max attempts `3` the two reachable waits are `2 s` then `4 s` (configure `max-attempts=4` or a custom list to use a third `8 s` delay) |
| `SIDECAR_CLEANUP_MIN_SUCCESS_RATIO` | `1.0` | Batch acceptance/cleanup threshold in `[0, 1]`; `0` disables cleanup and requires 100% acceptance |
| `SIDECAR_PRESENTATION_LANDSCAPE` | `crop` | Aura presentation mode for landscape photos (`crop` relies on Aura's default landscape crop; `fit` sends the full-image rect) |
| `SIDECAR_PRESENTATION_PORTRAIT` | `fit` | Aura presentation mode for portrait photos (`fit` sends `0,0,<width>,<height>`; explicit `crop` uses an untested centered 4:3 rect) |
| `AURA_API_BASE_URL` | `https://api.pushd.com/v5` | Unofficial Aura API base URL |
| `AURA_USER_ID` | unset | Pre-provisioned Aura user ID (required for `aura-api` with login disabled) |
| `AURA_AUTH_TOKEN` | unset | Pre-provisioned Aura auth token (required for `aura-api` with login disabled) |
| `AURA_FRAME_ID` | unset | Target frame ID; must be present in `AURA_FRAME_ALLOWLIST` |
| `AURA_FRAME_ALLOWLIST` | unset | Mandatory comma-separated allowlist of frame IDs; sidecar refuses missing/non-matching IDs |
| `AURA_TOKEN_CACHE_FILE` | `<state>/sidecar/aura-token.json` | Cached token file when login renewal is enabled |
| `AURA_COGNITO_REGION` | `us-east-1` | Cognito region for S3 upload credentials |
| `AURA_COGNITO_IDENTITY_POOL_ID` | `us-east-1:b92826c0-8274-43db-abff-136977c13598` | Cognito identity pool for upload credentials |
| `AURA_S3_BUCKET` | `images.senseapp.co` | Aura image upload bucket |
| `AURA_LOGIN_ENABLED` | `false` | Opt-in email/password login for token renewal |
| `AURA_EMAIL` | unset | Required when `AURA_LOGIN_ENABLED=true` |
| `AURA_PASSWORD` | unset | Required when `AURA_LOGIN_ENABLED=true` |

Secrets are supplied through environment variables or a local `chmod 600` `.env`
file; never commit real secrets. `.env`, `.env.*`, key/PEM files, `secrets/`,
`api-keys/`, runtime `data/`/`staging/` directories, state/token/lock files
(`state.json`, `aura-token.json`, `run.lock`) and logs are
ignored by both `.gitignore` and `.dockerignore` at the repository root and at nested
paths, and no secrets are baked into images or
`docker-compose.yml`. The Java processes read environment variables (not Docker
secret files); if an operator stores values in Docker secrets, export them into the
environment before invoking Compose. There is no silent fallback: a missing required
value fails loudly.

## NAS deployment with Docker Compose

`docker-compose.yml` defines two one-shot services sharing host bind-mount
directories (configurable via `STAGING_HOST_DIR`, `STATE_HOST_DIR`,
`EXPORT_HOST_DIR`; defaults `./data/staging`, `./data/state`, `./data/export` next
to the compose file):

| Mount | Sidecar | Curator | Contents |
| --- | --- | --- | --- |
| `/staging` | read-only | read-write | `manifest.json` and `batches/<batchId>/...` |
| `/state` | read-write | read-write | `/state/curator/state.json`, `/state/results/<batchId>.json`, `/state/sidecar/state.json`, `/state/sidecar/run.lock`, `/state/sidecar/aura-token.json` |
| `/export` | read-write | not mounted | `/export/<batchId>/<asset>-<localId>.jpg` and `result.json` for manual export |

The containers run as uid/gid `10001`, so prepare the host directories before the
first run (paths shown for a Synology volume):

```bash
sudo mkdir -p /volume1/docker/immich-frame-curator/data/{staging,state,export}
sudo chown -R 10001:10001 /volume1/docker/immich-frame-curator/data
```

Create `/volume1/docker/immich-frame-curator/.env` (`chmod 600`, not committed) from
the repository's [`.env.example`](.env.example). Fill in the Immich connection, adapter
selection, and Aura credentials/frame allowlist placeholders; uncomment the example
host paths if you use the Synology layout above. Optional overrides are listed in that
template; defaults are documented in the tables above.

Compose requires `IMMICH_BASE_URL`, `IMMICH_API_KEY` and `SIDECAR_ADAPTER` using
`${VAR:?...}` interpolation, so missing values fail before a container starts.
Aura credentials are passed through and validated by the `aura-api` adapter; a
missing frame ID/allowlist or credential fails with exit code `1` and never falls
back to another adapter. The `curator` service sets
`CURATOR_STAGING_DIR=/staging`, `CURATOR_STATE_FILE=/state/curator/state.json`,
`CURATOR_SIDECAR_RESULTS_DIR=/state/results` and live `CURATOR_DRY_RUN` default
`false` (the image's own default for direct jar runs is `true`).

Typical one-time commands from the compose directory:

```bash
docker compose pull
# Dry-run curation (no staging/state changes):
docker compose run --rm curator --dry-run
# Run the sidecar once (retries the current batch if its result is open):
docker compose run --rm sidecar
# Discard a permanently broken open batch, then allow a new batch next run:
docker compose run --rm curator --discard-open-batch
```

Explicit fallback: set `SIDECAR_ADAPTER=manual-export` (for example in `.env` or as
`SIDECAR_ADAPTER=manual-export docker compose run --rm sidecar`). The sidecar then
writes prepared JPEGs and `result.json` under `/export/<batchId>/` for upload via
Aura's official web uploader or USB/SD card. There is no automatic fallback from
`aura-api` to manual export.

### Scheduled orchestration (cron wrapper)

Install `scripts/run-curation.sh` next to the compose project (or set
`COMPOSE_FILE=/path/to/docker-compose.yml`). It runs the orchestration sequence on
the host:

1. If `/staging/manifest.json` does **not** exist, skip the pre-run sidecar (there is
   no batch to retry).
2. If `--discard-open-batch` was passed, skip the pre-run sidecar entirely even when a
   manifest exists, and still forward the flag to the curator. The operator is
   explicitly abandoning the current batch, so a persistently failing sidecar
   (including exit `1`) must not block the curator from discarding it.
3. Otherwise, if a manifest exists, run the sidecar first to retry any open batch.
   - exit `0` (success/skipped): continue.
   - exit `2` (partial): log it, remember the partial outcome, and continue; the
     curator will normally report the open batch.
   - exit `1` (fatal/config/validation) or any other code: abort with exit `1` before
     curation so a broken sidecar configuration does not accumulate new batches.
4. Run the curator.
   - exit `0`: completed. Record the manifest `batchId` before and after the curator
     run; the curator may create a new batch, skip because today's run already
     happened, or find no candidates.
   - exit `3`: open-batch skip, treated as an expected success (not a failure); no
     post-run sidecar.
   - exit `1` or other: failure; no post-run sidecar.
5. Run the sidecar again **only** when the curator exited `0` and the manifest
   `batchId` is present and changed from the value before the curator run. A missing
   or unchanged manifest means no new batch, so the post-run sidecar is skipped.
   - post-sidecar exit `2` -> overall exit `2`; exit `1`/other -> overall exit `1`.

Wrapper exit codes:

| Exit code | Meaning |
| --- | --- |
| `0` | Success or expected skip (curator exit `3`, same-day skip, or no new batch) |
| `2` | Sidecar reported a partial upload (open batch remains for retry) |
| `1` | Fatal error: curator error, sidecar fatal/config/validation error, or unexpected exit code |

Wrapper settings: `COMPOSE_FILE` (default `../docker-compose.yml` relative to the
script), `DOCKER_BIN` (default `docker`), `STAGING_DIR` (override manifest lookup path),
and `SIDECAR_COMMAND` / `CURATOR_COMMAND` for tests. `STAGING_HOST_DIR`, `STATE_HOST_DIR`
and `EXPORT_HOST_DIR` come from the environment or compose's `.env` file next to
`COMPOSE_FILE`; the wrapper reads `.env` only to locate the staging manifest and never
exports default host-dir values that would override custom `.env` paths. If neither the
environment nor `.env` sets a staging dir, it defaults to `./data/staging` relative to the
compose directory. All wrapper arguments are forwarded to the curator, e.g.
`scripts/run-curation.sh --discard-open-batch`; when `--discard-open-batch` is present the
wrapper skips the pre-run sidecar so a failing sidecar cannot prevent the curator from
discarding the open batch.

Example Synology Task Scheduler / cron entry (run daily at 06:00 and keep a log).
`data/` is owned by uid `10001`, so write the log to a directory owned by the cron
user instead of `data/`; create it first, for example
`sudo mkdir -p /volume1/docker/immich-frame-curator/logs && sudo chown <cron-user>:<cron-user> /volume1/docker/immich-frame-curator/logs`:

```cron
0 6 * * * /volume1/docker/immich-frame-curator/scripts/run-curation.sh >> /volume1/docker/immich-frame-curator/logs/run-curation.log 2>&1
```

The wrapper tests (`bash scripts/test-run-curation.sh`) cover missing manifests,
open-batch retry followed by curator exit `3`, new-batch post-sidecar execution,
same-day/no-new-batch skips, partial/fatal sidecar handling, curator errors, flag
forwarding including skipping a failing pre-run sidecar with `--discard-open-batch`,
custom `.env` host-dir handling without overriding Compose values, and that the wrapper
does not select or fall back upload adapters. `scripts/check-config-parity.py` (with
negative tests in `scripts/test-config-parity.sh`) runs in CI and checks defaults across
`application.properties`, Java `@WithDefault` mappings and default constants (including
`SidecarRunSettings` and `SidecarStateLayout`), `docker-compose.yml` env, volume, and
fixed service overrides, Containerfile `ENV` defaults, README, and `.env.example`;
`scripts/verify-e2e.sh` runs in CI against the built sidecar jar with synthetic
fixtures only, and `scripts/test-resolve-source-revision.sh` covers the publish
workflow revision, tag-release, and latest gating rules.

## Batch lifecycle, results, and retention

- `/staging/manifest.json` is written atomically by the curator (schema v1,
  `sinkId=aura`, `cleanupPolicy=replace-tracked|none`, SHA-256 per staged file).
  Staged originals live under `/staging/batches/<batchId>/` with relative
  `stagedFile` paths.
- Sidecar results are versioned per-batch files at
  `/state/results/<batchId>.json` (statuses `success`, `partial`, `failed`,
  `discarded`; item statuses `uploaded`, `skipped`, `failed`). Results also record
  `cleanupStatus` (`skipped`, `succeeded`, `failed`), `cleanupError`, and `dryRun`
  (default `false`; legacy results without these fields parse as `skipped`/null/false).
  Sidecar tracking state is `/state/sidecar/state.json`.
- The `dry-run` adapter writes a marked `dryRun=true` result for fixture verification
  but does not mutate sidecar state, run cleanup (`cleanupStatus=skipped`), or
  overwrite an existing production result. Real sidecar runs ignore existing dry-run
  results, and the curator ignores dry-run results for open-batch detection,
  reconciliation, and staging retention, so a dry run never consumes a batch.
- A sidecar run holds an exclusive OS file lock at `/state/sidecar/run.lock` for its
  duration. If another sidecar process is already running against the same state volume,
  the second exits `1` with a clear "already in progress" error and writes no state or
  results; the OS releases the lock on normal exit or crash, so no stale lock remains.
- A missing result for the current manifest, or a `partial`/`failed` result, is an
  open batch. The curator refuses to create a new batch (`3`) until the sidecar
  succeeds/retries or an operator runs `--discard-open-batch`. Discard records the
  batch in curator state and writes/updates its result file as `discarded` (preserving
  existing items), so the sidecar exits `0` and stops retrying the abandoned manifest
  even when curation creates no new batch; a discard also bypasses the same-day
  "already ran" guard so a new batch can be created immediately. The sidecar reads the
  manifest `batchId` and short-circuits a `discarded` or clean `success` result before
  validating staged files, so a broken discarded manifest cannot block cron runs.
  Partial Aura assets—including assets whose sink ID was created by `batch_update`
  before a later presentation/date step failed—remain tracked and are cleaned up when
  a later batch is accepted.
- Sidecar state is loaded and validated before any upload, and tracked sink IDs are
  persisted after each tracked item so an interrupted batch retains them.
- Curator reconciles confirmed sidecar uploads into curator state/cooldown only for
  items with a `sinkAssetId`; staging alone does not mark uploads confirmed.
- Cleanup removes only previously tracked Aura assets not in the accepted current
  batch (matched defensively by both `sinkAssetId` and `local_identifier`), and only
  when the manifest cleanup policy is `replace-tracked`, the adapter performs remote
  cleanup, and the success ratio meets `SIDECAR_CLEANUP_MIN_SUCCESS_RATIO` (`0`
  disables cleanup). Untracked frame content is never removed. Permanent per-asset
  `remove_asset` failures do not stop later targets; auth, network, and rate-limit
  failures abort and retry remaining targets with the configured attempt/backoff
  settings. Cleanup removals are paced by
  `SIDECAR_UPLOAD_DELAY_BETWEEN_ASSETS_MS`. Batch status is based on upload
  acceptance only: a cleanup failure keeps
  an accepted batch `success` (exit `0`) while recording `cleanupStatus=failed` and
  `cleanupError`, logging the failure, and retaining unremoved tracking records so the
  next sidecar run retries cleanup only—without re-uploading failed/skipped items—and
  updates the result.
- Old batch directories under `/staging/batches` are pruned only after the current
  batch has a successful sidecar result; `CURATOR_STAGING_RETENTION` defaults to
  keeping the last successful batch (`1`), while open/partial batches remain for
  retries.
- Manual export writes prepared JPEGs and `result.json` under
  `/export/<batchId>/`; it does not track remote Aura assets and cleanup is a no-op
  (`cleanupStatus=skipped`). Exported items have no `sinkAssetId`, so they do not
  enter cooldown and the curator treats their successful batch as closed.
- Operator-facing outputs (batch results, export files, sidecar/curator state) are
  written with mode `0644` on POSIX filesystems; the Aura token cache stays `0600`.
  Fatal sidecar errors print redacted exception types/messages, and a redacted stack
  trace is emitted at DEBUG log level for the sidecar logger.

Exit codes:

| Component | `0` | `1` | `2` | `3` |
| --- | --- | --- | --- | --- |
| Curator | Completed (new batch or skip/no-selection/dry-run) | Error | — | Skipped because a batch is open |
| Sidecar | Success or skipped (already successful/discarded batch; cleanup failure stays `0` on an accepted batch) | Fatal/config/validation error, overlapping run lock, or failed result | Partial upload (open batch remains) | — |
| Wrapper | Success or expected skip | Fatal error | Partial upload | — |

## Aura API status

The Aura API adapter is implemented behind `UploadPort` and aligned with the completed
manual Aura Aspen spike (`docs/spikes/aura-spike-results.md`). Observed adjustments
include integer pixel `user_*_rect` crop/fit geometry: full-image fit sends
`0,0,<width>,<height>` (spike-confirmed), landscape crop relies on Aura's default
landscape crop without a `crop.json` request (spike D5), and an explicit centered 4:3
rect for non-default portrait `crop` mode is an untested adapter design assumption (not
exercised by the spike). Also observed: `batch_update` with integer `orientation=1` and
`modified_at=null`, capture timestamps sent as UTC microseconds
(`yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'`, spike T4) for both `batch_update` and a separate
`POST /assets/update_taken_at_date.json` call after each successful upload so
re-uploads with changed capture dates update `taken_at` (unwrapping its
`{"asset": {...}, "analytics_optout": ...}` response); if that call or `crop.json`
fails after `batch_update`, the failed outcome keeps the known `sinkAssetId` so the
sidecar tracks the created asset for later cleanup. Cleanup uses
`POST /frames/{frame_id}/remove_asset.json` with `asset_local_identifier`. S3
uploads use path-style URLs (`https://s3.<region>.amazonaws.com/<bucket>/<key>`) with
SigV4 signing over the same path so dotted buckets such as `images.senseapp.co` do not
fail TLS hostname verification, and transport failures retain the redacted cause
class/detail for diagnosis. SQS
polling is not used; cleanup and inventory rely on tracked sidecar state rather than
the frame's stale `num_assets` counter (listing requires `filter=all` per the spike).
The spike did not observe 401/475/429 error response shapes (T8), so auth-failure and
rate-limit handling remains conservative and based on community observations. See
[docs/spikes/aura-spike-results.md](docs/spikes/aura-spike-results.md) and
[docs/spikes/aura-spike-runbook.md](docs/spikes/aura-spike-runbook.md). Automated
tests and `scripts/verify-e2e.sh` use fakes/fixtures only and make no live Aura,
S3, Cognito, or Immich calls.

## Credits and provenance

The Aura API is unofficial and was reverse-engineered by the community. The Java Aura
API adapter in this repository is an independent implementation; see
[CREDITS.md](CREDITS.md) for the referenced projects, their licenses, and provenance.
This project is licensed under the [MIT License](LICENSE).

See [docs/adr/0001-architecture.md](docs/adr/0001-architecture.md) for the original
architecture decisions.
