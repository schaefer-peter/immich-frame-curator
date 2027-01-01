# Coding standards

Judgement calls for code review that tooling cannot enforce. Checkstyle, SpotBugs, and the test suites cover mechanical style; apply these rules during review.

## External boundaries are proven with the concrete implementation

For every concrete external client or protocol adapter (HTTP, S3, signing, encoding, serialization), at least one test must exercise the real implementation against a stubbed transport. Assert the details a fake bypasses: URL/host/TLS assumptions, path or canonical request, signing headers, payload shape, error classification, and secret redaction. Replacing the whole client with a fake does not prove the client works.

## Cross-component contracts are tested across the real boundary

When components exchange files, paths, supported formats, or schemas, test the handoff with real filesystem artifacts (manifest, result, state) or real encoders, not only isolated fakes. Verify that what the producer emits the consumer can process, including configuration defaults.

## Defaults stay in one source or have a drift check

Lists and defaults duplicated across Java code, `application.properties`, Compose, and README are a defect unless a single shared source or a parity test keeps them in lockstep. Prefer one source of truth; otherwise add a check covering every copy.

## Stateful lifecycles get file-level end-to-end coverage

For stateful flows crossing runs or processes (dry-run vs real, open-batch and discard recovery, retry and cleanup, reconciliation, retention), add a test that drives the real file layout and verifies both the success and recovery paths. Fake-only service tests do not prove the lifecycle is safe.

## Review findings cite evidence and uncertainty

Each finding names the file and line and explains the concrete failure path. State when a finding is inferred rather than executed, and call out partial diffs instead of treating them as approval.
