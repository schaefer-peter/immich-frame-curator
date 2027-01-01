#!/usr/bin/env python3
"""Standard-library unit tests for ai_review.py (no network access)."""

from __future__ import annotations

import contextlib
import io
import json
import os
import re
import signal
import subprocess
import sys
import tempfile
import unittest
import urllib.error
import urllib.parse
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import ai_review  # noqa: E402


FILE_BODY = "\n".join(f"+line {i:02d} of change" for i in range(6))


def make_section(path: str, body: str = FILE_BODY) -> str:
    return (
        f"diff --git a/{path} b/{path}\n"
        f"--- a/{path}\n"
        f"+++ b/{path}\n"
        "@@ -1,6 +1,6 @@\n"
        f"{body}\n"
    )


def make_diff(paths: list[str]) -> str:
    return "".join(make_section(path) for path in paths)


def make_pull(sha: str = "abcdef1234567890abcdef1234567890abcdef12") -> dict:
    return {
        "title": "Test pull request",
        "number": 42,
        "body": "A test description",
        "user": {"login": "alice"},
        "head": {"ref": "feature", "sha": sha},
        "base": {"ref": "main"},
        "changed_files": 1,
        "additions": 1,
        "deletions": 0,
    }


class FakeGitHub:
    def __init__(
        self,
        pull: dict,
        diff: str,
        comments: list | None = None,
        *,
        pull_sequence: list[dict] | None = None,
        diff_error: Exception | None = None,
    ):
        self.pull = pull
        self.diff = diff
        self.comments = comments or []
        self.pull_sequence = pull_sequence
        self.pull_requests = 0
        self.diff_error = diff_error
        self.diff_requests = 0
        self.comment_requests: list[str] = []
        self.posted_body: str | None = None
        self.patched_body: str | None = None
        self.patched_id: str | None = None

    def github_json(self, method: str, url: str, token: str, body=None):
        if method == "GET" and "/pulls/" in url:
            self.pull_requests += 1
            if self.pull_sequence is not None:
                index = min(self.pull_requests - 1, len(self.pull_sequence) - 1)
                return self.pull_sequence[index]
            return self.pull
        if method == "GET" and "/comments?per_page=" in url:
            self.comment_requests.append(url)
            parse = urllib.parse.urlparse(url)
            query = urllib.parse.parse_qs(parse.query)
            per_page = int(query.get("per_page", ["100"])[0])
            page = int(query.get("page", ["1"])[0])
            start = (page - 1) * per_page
            return self.comments[start:start + per_page]
        if method == "POST" and url.endswith("/comments"):
            self.posted_body = body["body"]
            return {"id": 101}
        if method == "PATCH" and "/issues/comments/" in url:
            self.patched_body = body["body"]
            self.patched_id = url.rsplit("/", 1)[-1]
            return {}
        raise AssertionError(f"Unexpected GitHub call: {method} {url}")

    def github_request(self, method: str, url: str, token: str, body=None, accept: str = ""):
        if method == "GET" and accept.endswith(".diff"):
            self.diff_requests += 1
            if self.diff_error is not None:
                raise self.diff_error
            return self.diff
        raise AssertionError(f"Unexpected GitHub request: {method} {url} {accept}")


class PublishFailingGitHub(FakeGitHub):
    def github_json(self, method: str, url: str, token: str, body=None):
        if method == "POST" and url.endswith("/comments"):
            raise RuntimeError("publish boom")
        return super().github_json(method, url, token, body)


class EnvTestCase(unittest.TestCase):
    def base_env(self, **overrides) -> dict:
        env = {
            "OPENROUTER_API_KEY": "sk-test",
            "GITHUB_TOKEN": "gh-token",
            "GITHUB_REPOSITORY": "owner/repo",
            "PR_NUMBER": "42",
            "OPENROUTER_MODEL": "test/model",
            "OPENROUTER_MAX_TOKENS": "1000",
        }
        env.update(overrides)
        return env

    def run_main(
        self,
        env: dict,
        github: FakeGitHub,
        review_side_effect,
        *,
        monotonic=None,
    ):
        summaries: list[str] = []
        stderr = io.StringIO()
        review_mock = mock.Mock(side_effect=review_side_effect)
        monotonic_patch = (
            mock.patch.object(ai_review.time, "monotonic", side_effect=monotonic)
            if monotonic is not None
            else contextlib.nullcontext()
        )
        try:
            with mock.patch.dict(os.environ, env, clear=True):
                with mock.patch.object(ai_review, "github_json", side_effect=github.github_json):
                    with mock.patch.object(
                        ai_review, "github_request", side_effect=github.github_request
                    ):
                        with mock.patch.object(
                            ai_review, "review_with_openrouter", review_mock
                        ):
                            with mock.patch.object(
                                ai_review, "write_summary", side_effect=summaries.append
                            ):
                                with monotonic_patch:
                                    with contextlib.redirect_stdout(io.StringIO()):
                                        with contextlib.redirect_stderr(stderr):
                                            result = ai_review.main()
        finally:
            self.stderr_output = stderr.getvalue()
            self.summaries = summaries
        return result, review_mock, summaries


class FilterDiffTests(unittest.TestCase):
    def test_filters_generated_binary_and_lock_files(self):
        diff = make_diff(
            [
                "docs/notes.md",
                "gradle/wrapper/gradle-wrapper.jar",
                "package-lock.json",
                "yarn.lock",
                "web/app.min.js",
                "curator/src/App.java",
                "images/photo.png",
            ]
        )
        binary_section = (
            "diff --git a/src/Thing.class b/src/Thing.class\n"
            "Binary files a/src/Thing.class and b/src/Thing.class differ\n"
        )
        git_binary_section = (
            "diff --git a/data/blob.bin b/data/blob.bin\n"
            "GIT binary patch\nliteral 10\n"
        )
        filtered = ai_review.filter_diff(diff + binary_section + git_binary_section)
        self.assertIn("diff --git a/docs/notes.md b/docs/notes.md", filtered)
        self.assertIn("diff --git a/curator/src/App.java b/curator/src/App.java", filtered)
        self.assertNotIn("gradle-wrapper.jar", filtered)
        self.assertNotIn("package-lock.json", filtered)
        self.assertNotIn("yarn.lock", filtered)
        self.assertNotIn("app.min.js", filtered)
        self.assertNotIn("photo.png", filtered)
        self.assertNotIn("Thing.class", filtered)
        self.assertNotIn("blob.bin", filtered)

    def test_retains_text_sections_mentioning_binary_markers_in_content(self):
        body = "\n".join(
            [
                "+message = 'Binary files a/x and b/x differ'",
                "+pattern = 'GIT binary patch'",
                " Binary files a/context and b/context differ",
                "-GIT binary patch",
            ]
        )
        section = make_section("scripts/filter.py", body)

        self.assertEqual(ai_review.filter_diff(section), section)

    def test_skips_real_binary_markers_but_keeps_mentioning_sections(self):
        normal = make_section(
            "docs/guide.md",
            "+Binary files a/fake and b/fake differ\n+literal GIT binary patch",
        )
        binary = (
            "diff --git a/assets/blob.dat b/assets/blob.dat\n"
            "Binary files a/assets/blob.dat and b/assets/blob.dat differ\n"
        )
        git_binary = (
            "diff --git a/assets/packed.dat b/assets/packed.dat\n"
            "GIT binary patch\nliteral 10\n"
        )

        filtered = ai_review.filter_diff(normal + binary + git_binary)

        self.assertEqual(filtered, normal)
        self.assertIn("docs/guide.md", filtered)
        self.assertNotIn("assets/blob.dat", filtered)
        self.assertNotIn("assets/packed.dat", filtered)

    def test_empty_diff_returns_empty_string(self):
        self.assertEqual(ai_review.filter_diff(""), "")
        self.assertEqual(ai_review.filter_diff("  \n"), "")

    def test_preserves_section_bytes_exactly(self):
        diff = make_diff(["a.txt", "b.txt"])
        filtered = ai_review.filter_diff(diff)
        self.assertEqual(filtered, diff)

    def test_filters_skipped_pattern_matching_path_with_spaces(self):
        diff = make_diff(["docs/generated report.lock", "docs/keep.md"])
        filtered = ai_review.filter_diff(diff)
        self.assertNotIn("generated report.lock", filtered)
        self.assertIn("docs/keep.md", filtered)


class ChunkingTests(unittest.TestCase):
    def test_small_diff_is_single_chunk_identical_to_filtered_diff(self):
        diff = make_diff(["a.txt", "b.txt"])
        chunks = ai_review.chunk_diff(diff, 100_000)
        self.assertEqual(chunks, [diff])

    def test_empty_diff_produces_no_chunks(self):
        self.assertEqual(ai_review.chunk_diff("", 100), [])

    def test_packs_files_respecting_boundaries_and_completeness(self):
        paths = [f"src/File{i}.java" for i in range(7)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)

        chunks = ai_review.chunk_diff(diff, max_chars)

        self.assertGreater(len(chunks), 1)
        self.assertEqual("".join(chunks), diff)
        for chunk in chunks:
            self.assertLessEqual(len(chunk), max_chars)
        # Each section is small enough to fit and must not be split across chunks.
        for section in sections:
            self.assertTrue(any(section in chunk for chunk in chunks))

    def test_large_single_section_splits_at_line_boundaries(self):
        path = "src/Big.java"
        section = make_section(path, "\n".join(f"+line {i}" for i in range(60)))
        limit = 180
        chunks = ai_review.chunk_diff(section, limit)

        self.assertGreater(len(chunks), 1)
        header = f"diff --git a/{path} b/{path}\n"
        hunk = "@@ -1,6 +1,6 @@\n"
        for chunk in chunks:
            self.assertLessEqual(len(chunk), limit)
            self.assertTrue(chunk.endswith("\n"))
        # Every continuation starts with the continuation marker, file header
        # and active hunk, then resumes on a complete line boundary.
        self.assertIn("continuation", ai_review.CONTINUATION_MARKER.lower())
        for chunk in chunks[1:]:
            self.assertTrue(
                chunk.startswith(ai_review.CONTINUATION_MARKER + header + hunk)
            )
            self.assertEqual(ai_review.files_in_chunk(chunk), [path])
            self.assertTrue(
                chunk[len(ai_review.CONTINUATION_MARKER + header + hunk):].startswith(
                    "+line "
                )
            )
        payload_lines = [line for line in section.splitlines() if line.startswith("+line ")]
        recovered = []
        for chunk in chunks:
            recovered.extend(
                line for line in chunk.splitlines() if line.startswith("+line ")
            )
        self.assertEqual(recovered, payload_lines)

    def test_oversized_single_line_is_hard_split_without_loss(self):
        header = "diff --git a/x b/x\n"
        section = header + "+" + "a" * 500 + "\n"
        limit = 140
        chunks = ai_review.split_section(section, limit)
        recovered = chunks[0]
        continuation_prefix = ai_review.CONTINUATION_MARKER + header
        for chunk in chunks[1:]:
            self.assertTrue(chunk.startswith(continuation_prefix))
            self.assertIn(ai_review.CONTINUATION_MARKER.strip(), chunk)
            self.assertEqual(ai_review.files_in_chunk(chunk), ["x"])
            recovered += chunk[len(continuation_prefix):]
        self.assertEqual(recovered, section)
        for chunk in chunks:
            self.assertLessEqual(len(chunk), limit)
            self.assertTrue(chunk)

    def test_invalid_limits_are_rejected(self):
        with self.assertRaises(ValueError):
            ai_review.chunk_diff("diff --git a/x b/x\n", 0)
        with self.assertRaises(ValueError):
            ai_review.split_section("abc", -1)

    def test_files_in_chunk_lists_file_paths(self):
        chunk = make_diff(["a.txt", "dir/b.java"])
        self.assertEqual(ai_review.files_in_chunk(chunk), ["a.txt", "dir/b.java"])

    def test_files_in_chunk_handles_paths_with_spaces(self):
        path = "docs/my report.md"
        chunk = make_diff([path])

        self.assertEqual(ai_review.files_in_chunk(chunk), [path])
        header_only = f"diff --git a/{path} b/{path}\n@@ -1 +1 @@\n-a\n+b\n"
        self.assertEqual(ai_review.files_in_chunk(header_only), [path])

    def test_files_in_chunk_decodes_git_quoted_non_ascii_paths(self):
        old_path = r"docs/caf\303\251 old report.txt"
        new_path = r"docs/caf\303\251 new report.txt"
        section = (
            f'diff --git "a/{old_path}" "b/{new_path}"\n'
            f'--- "a/{old_path}"\n'
            f'+++ "b/{new_path}"\n'
            "@@ -1 +1 @@\n-a\n+b\n"
        )

        self.assertEqual(
            ai_review.files_in_chunk(section),
            ["docs/café new report.txt"],
        )
        header_only = section.splitlines()[0] + "\n@@ -1 +1 @@\n-a\n+b\n"
        self.assertEqual(
            ai_review.files_in_chunk(header_only),
            ["docs/café new report.txt"],
        )

    def test_files_in_chunk_handles_deleted_and_added_files_with_spaces(self):
        deleted = (
            "diff --git a/docs/old report.md b/docs/old report.md\n"
            "--- a/docs/old report.md\t\n"
            "+++ /dev/null\n"
            "@@ -1 +0,0 @@\n-old\n"
        )
        added = (
            "diff --git a/docs/new report.md b/docs/new report.md\n"
            "--- /dev/null\n"
            "+++ b/docs/new report.md\t\n"
            "@@ -0,0 +1 @@\n+new\n"
        )
        self.assertEqual(ai_review.files_in_chunk(deleted), ["docs/old report.md"])
        self.assertEqual(ai_review.files_in_chunk(added), ["docs/new report.md"])

    def test_files_in_chunk_prefers_new_path_from_rename_headers(self):
        section = (
            "diff --git a/docs/old name.txt b/docs/new name.txt\n"
            "--- a/docs/old name.txt\n"
            "+++ b/docs/new name.txt\n"
            "@@ -1 +1 @@\n-a\n+b\n"
        )
        self.assertEqual(ai_review.files_in_chunk(section), ["docs/new name.txt"])

    def test_continuation_chunks_carry_file_header_and_current_hunk(self):
        path = "src/Big.java"
        section = (
            f"diff --git a/{path} b/{path}\n"
            f"--- a/{path}\n"
            f"+++ b/{path}\n"
            "@@ -1,3 +1,3 @@\n"
            "+first hunk line 1\n"
            "+first hunk line 2\n"
            "@@ -100,3 +100,3 @@\n"
            + "".join(f"+second hunk line {i:02d}\n" for i in range(1, 20))
        )
        limit = 160

        chunks = ai_review.chunk_diff(section, limit)

        self.assertGreater(len(chunks), 2)
        for chunk in chunks:
            self.assertLessEqual(len(chunk), limit)
            self.assertEqual(ai_review.files_in_chunk(chunk), [path])
        for chunk in chunks[1:]:
            lines = chunk.splitlines()
            self.assertEqual(lines[0], ai_review.CONTINUATION_MARKER.strip())
            self.assertIn("continuation", lines[0].lower())
            self.assertEqual(lines[1], f"diff --git a/{path} b/{path}")
            self.assertTrue(lines[2].startswith("@@ "))
            self.assertEqual(ai_review.files_in_chunk(chunk), [path])
        payload_lines = [
            line for line in section.splitlines() if line.startswith("+first") or line.startswith("+second")
        ]
        recovered_payload_lines = []
        for chunk in chunks:
            recovered_payload_lines.extend(
                line
                for line in chunk.splitlines()
                if line.startswith("+first") or line.startswith("+second")
            )
        self.assertEqual(recovered_payload_lines, payload_lines)

    def test_too_small_limit_for_continuation_context_raises_clear_error(self):
        section = make_section("src/Big.java", "\n".join(f"+line {i:03d}" for i in range(20)))

        with self.assertRaisesRegex(ValueError, r"too small.*continuation context"):
            ai_review.chunk_diff(section, 25)


class GitHubRequestTests(unittest.TestCase):
    class FakeResponse:
        def __init__(self, body: bytes):
            self.body = body

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

        def read(self):
            return self.body

    def test_github_request_get_sets_headers_method_and_timeout(self):
        url = "https://api.github.com/repos/owner/repo/pulls/42"
        captured = {}

        def fake_urlopen(request, timeout=None):
            captured["request"] = request
            captured["timeout"] = timeout
            return self.FakeResponse(b"diff --git a/a b/a\n")

        with mock.patch.object(
            ai_review.urllib.request, "urlopen", side_effect=fake_urlopen
        ):
            raw = ai_review.github_request(
                "GET",
                url,
                "gh-secret-token",
                accept="application/vnd.github.v3.diff",
            )

        self.assertEqual(raw, "diff --git a/a b/a\n")
        request = captured["request"]
        self.assertEqual(request.full_url, url)
        self.assertEqual(request.get_method(), "GET")
        self.assertIsNone(request.data)
        self.assertEqual(captured["timeout"], 60)
        self.assertEqual(request.get_header("Authorization"), "Bearer gh-secret-token")
        self.assertEqual(
            request.get_header("Accept"), "application/vnd.github.v3.diff"
        )
        self.assertEqual(
            request.get_header("X-github-api-version"), "2022-11-28"
        )
        self.assertEqual(
            request.get_header("User-agent"), "immich-frame-curator-ai-review"
        )
        self.assertIsNone(request.get_header("Content-type"))

    def test_github_json_post_and_patch_send_json_body_with_default_accept(self):
        for method in ("POST", "PATCH"):
            with self.subTest(method=method):
                url = f"https://api.github.com/repos/owner/repo/issues/comments/{method}"
                captured = {}
                body = {"body": "review text"}

                def fake_urlopen(request, timeout=None, captured=captured):
                    captured["request"] = request
                    captured["timeout"] = timeout
                    return self.FakeResponse(b'{"id": 101}')

                with mock.patch.object(
                    ai_review.urllib.request, "urlopen", side_effect=fake_urlopen
                ):
                    result = ai_review.github_json(
                        method, url, "gh-secret-token", body
                    )

                self.assertEqual(result, {"id": 101})
                request = captured["request"]
                self.assertEqual(request.full_url, url)
                self.assertEqual(request.get_method(), method)
                self.assertEqual(captured["timeout"], 60)
                self.assertEqual(
                    request.get_header("Accept"), "application/vnd.github+json"
                )
                self.assertEqual(
                    request.get_header("Content-type"), "application/json"
                )
                self.assertEqual(request.get_header("Authorization"), "Bearer gh-secret-token")
                self.assertEqual(json.loads(request.data.decode("utf-8")), body)

    def test_github_json_empty_response_returns_none(self):
        with mock.patch.object(
            ai_review.urllib.request,
            "urlopen",
            return_value=self.FakeResponse(b""),
        ):
            result = ai_review.github_json(
                "PATCH",
                "https://api.github.com/repos/owner/repo/issues/comments/1",
                "gh-secret-token",
                {"body": "x"},
            )
        self.assertIsNone(result)

    def test_github_request_http_error_raises_github_api_error_with_redacted_token(self):
        token = "gh-secret-token-SENTINEL"
        url = "https://api.github.com/repos/owner/repo/issues/comments/1"
        error = urllib.error.HTTPError(
            url,
            422,
            "unprocessable",
            {},
            io.BytesIO(f'{{"message": "rejected {token}"}}'.encode("utf-8")),
        )
        with mock.patch.object(
            ai_review.urllib.request, "urlopen", side_effect=error
        ):
            with self.assertRaises(ai_review.GitHubAPIError) as context:
                ai_review.github_request("PATCH", url, token, {"body": "x"})

        exception = context.exception
        self.assertEqual(exception.method, "PATCH")
        self.assertEqual(exception.url, url)
        self.assertEqual(exception.status, 422)
        self.assertIn("HTTP 422", str(exception))
        self.assertIn("rejected", str(exception))
        self.assertIn("[REDACTED]", exception.details)
        self.assertNotIn(token, str(exception))
        self.assertNotIn(token, exception.details)

    def test_github_request_url_error_raises_runtime_error_without_token(self):
        token = "gh-secret-token-SENTINEL"
        url = "https://api.github.com/repos/owner/repo/pulls/42"
        error = urllib.error.URLError(f"connection failed for {token}")
        with mock.patch.object(
            ai_review.urllib.request, "urlopen", side_effect=error
        ):
            with self.assertRaises(RuntimeError) as context:
                ai_review.github_request("GET", url, token)

        message = str(context.exception)
        self.assertIn("GitHub API GET", message)
        self.assertIn("connection failed", message)
        self.assertIn("[REDACTED]", message)
        self.assertNotIn(token, message)


class CommentFlowTests(EnvTestCase):
    def test_single_chunk_preserves_single_call_comment_and_head_sha_fallback(self):
        pull = make_pull()
        diff = make_diff(["docs/a.md"])
        github = FakeGitHub(pull, diff)

        result, review_mock, summaries = self.run_main(
            self.base_env(),
            github,
            ["## Summary\nSingle review"],
        )

        self.assertEqual(result, 0)
        self.assertEqual(review_mock.call_count, 1)
        _, call_kwargs = review_mock.call_args
        self.assertEqual(review_mock.call_args.args[3], diff)
        self.assertEqual(call_kwargs["chunk_count"], 1)
        body = github.posted_body
        self.assertIsNotNone(body)
        self.assertTrue(body.startswith(ai_review.COMMENT_MARKER))
        self.assertIn("## Summary\nSingle review", body)
        self.assertIn("`abcdef123456`", body)
        self.assertIn("**Model:** `test/model`", body)
        self.assertNotIn("### Chunk", body)
        self.assertNotIn("Partial review", body)
        self.assertNotIn("Coverage:", body)
        self.assertEqual(len(summaries), 1)
        self.assertIn("Single review", summaries[0])

    def test_empty_env_values_use_script_defaults(self):
        github = FakeGitHub(make_pull(), make_diff(["docs/a.md"]))

        result, review_mock, _ = self.run_main(
            self.base_env(
                OPENROUTER_MODEL="",
                OPENROUTER_MAX_TOKENS="",
                MAX_DIFF_CHARS="",
                MAX_REVIEW_CHUNKS="",
                REVIEW_DEADLINE_SECONDS="",
            ),
            github,
            ["review result"],
        )

        self.assertEqual(result, 0)
        self.assertEqual(review_mock.call_args.args[1], ai_review.DEFAULT_MODEL)
        self.assertEqual(review_mock.call_args.args[4], ai_review.DEFAULT_MAX_TOKENS)
        self.assertIn(f"**Model:** `{ai_review.DEFAULT_MODEL}`", github.posted_body)

    def test_stale_pr_head_sha_env_is_ignored_in_favor_of_verified_live_head(self):
        pull = make_pull(sha="1111111111111111111111111111111111111111")
        diff = make_diff(["docs/a.md"])
        github = FakeGitHub(pull, diff)

        result, _, _ = self.run_main(
            self.base_env(PR_HEAD_SHA="2222222222222222222222222222222222222222"),
            github,
            ["## Summary\nok"],
        )

        self.assertEqual(result, 0)
        self.assertIn("`111111111111`", github.posted_body)
        self.assertNotIn("`222222222222`", github.posted_body)
        self.assertFalse(hasattr(ai_review, "resolve_head_sha"))
        self.assertNotIn("PR_HEAD_SHA", Path(ai_review.__file__).read_text(encoding="utf-8"))
        workflow = (
            Path(ai_review.__file__).resolve().parents[1]
            / "workflows"
            / "ai-review.yml"
        ).read_text(encoding="utf-8")
        self.assertNotIn("PR_HEAD_SHA", workflow)

    def test_updates_existing_bot_comment_with_same_marker(self):
        pull = make_pull()
        diff = make_diff(["docs/a.md"])
        github = FakeGitHub(
            pull,
            diff,
            comments=[
                {"id": 5, "body": "human comment", "user": {"login": "alice"}},
                {
                    "id": 7,
                    "body": f"{ai_review.COMMENT_MARKER}\nold body",
                    "user": {"login": "github-actions[bot]"},
                },
            ],
        )

        result, _, _ = self.run_main(self.base_env(), github, ["new review"])

        self.assertEqual(result, 0)
        self.assertIsNone(github.posted_body)
        self.assertIsNotNone(github.patched_body)
        self.assertTrue(github.patched_body.startswith(ai_review.COMMENT_MARKER))
        self.assertIn("new review", github.patched_body)

    def test_updates_existing_marked_comment_found_on_second_page(self):
        pull = make_pull()
        diff = make_diff(["docs/a.md"])
        comments = [
            {"id": i, "body": f"human comment {i}", "user": {"login": "alice"}}
            for i in range(1, 101)
        ]
        comments.append(
            {
                "id": 999,
                "body": f"{ai_review.COMMENT_MARKER}\nold body",
                "user": {"login": "github-actions[bot]"},
            }
        )
        github = FakeGitHub(pull, diff, comments=comments)

        result, _, _ = self.run_main(self.base_env(), github, ["new review"])

        self.assertEqual(result, 0)
        self.assertIsNone(github.posted_body)
        self.assertEqual(github.patched_id, "999")
        self.assertIsNotNone(github.patched_body)
        self.assertIn("new review", github.patched_body)
        self.assertGreaterEqual(len(github.comment_requests), 2)
        self.assertTrue(github.comment_requests[0].endswith("page=1"))
        self.assertTrue(github.comment_requests[1].endswith("page=2"))

    def test_multi_chunk_aggregates_full_coverage_into_one_comment(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        expected_chunks = ai_review.chunk_diff(diff, max_chars)
        self.assertGreater(len(expected_chunks), 1)
        pull = make_pull()
        github = FakeGitHub(pull, diff)
        reviews = [f"review for call {i}" for i in range(1, len(expected_chunks) + 1)]

        result, review_mock, summaries = self.run_main(
            self.base_env(MAX_DIFF_CHARS=str(max_chars)),
            github,
            reviews,
        )

        self.assertEqual(result, 0)
        self.assertEqual(review_mock.call_count, len(expected_chunks))
        for index, call in enumerate(review_mock.call_args_list, start=1):
            self.assertEqual(call.kwargs["chunk_index"], index)
            self.assertEqual(call.kwargs["chunk_count"], len(expected_chunks))
            self.assertTrue(call.kwargs["chunk_files"])
            self.assertEqual(call.kwargs["chunk_files"][0], paths[index - 1])

        body = github.posted_body
        self.assertEqual(body.count(ai_review.COMMENT_MARKER), 1)
        self.assertIn(f"**Coverage:** reviewed the full filtered diff in {len(expected_chunks)} chunks", body)
        self.assertNotIn("Partial review", body)
        for index in range(1, len(expected_chunks) + 1):
            self.assertIn(f"### Chunk {index}/{len(expected_chunks)}", body)
            self.assertIn(paths[index - 1], body)
            self.assertIn(f"review for call {index}", body)
        self.assertIn("Coverage:", summaries[0])

    def test_max_review_chunks_marks_review_explicitly_partial(self):
        paths = [f"src/File{i}.java" for i in range(5)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        all_chunks = ai_review.chunk_diff(diff, max_chars)
        self.assertEqual(len(all_chunks), 5)
        pull = make_pull()
        github = FakeGitHub(pull, diff)

        result, review_mock, summaries = self.run_main(
            self.base_env(MAX_DIFF_CHARS=str(max_chars), MAX_REVIEW_CHUNKS="2"),
            github,
            ["review 1", "review 2"],
        )

        self.assertEqual(result, 0)
        self.assertEqual(review_mock.call_count, 2)
        self.assertEqual(review_mock.call_args_list[0].args[3], all_chunks[0])
        self.assertEqual(review_mock.call_args_list[1].args[3], all_chunks[1])

        body = github.posted_body
        self.assertIn("**Partial review:**", body)
        self.assertIn("requires 5 chunks", body)
        self.assertIn("`MAX_REVIEW_CHUNKS=2`", body)
        self.assertIn("Reviewed", body)
        self.assertIn("3 chunk(s)", body)
        self.assertNotIn("reviewed the full filtered diff", body)
        self.assertIn("### Chunk 1/5", body)
        self.assertIn("### Chunk 2/5", body)
        self.assertNotIn("### Chunk 3/5", body)
        self.assertIn("Partial review", summaries[0])

    def test_oversized_file_continuation_is_listed_in_every_chunk_heading_and_prompt(self):
        path = "src/Big.java"
        section = make_section(path, "\n".join(f"+line {i:03d} of change" for i in range(60)))
        max_chars = 260
        expected_chunks = ai_review.chunk_diff(section, max_chars)
        self.assertGreater(len(expected_chunks), 2)
        github = FakeGitHub(make_pull(), section)
        reviews = [f"review for chunk {i}" for i in range(1, len(expected_chunks) + 1)]

        result, review_mock, summaries = self.run_main(
            self.base_env(MAX_DIFF_CHARS=str(max_chars)),
            github,
            reviews,
        )

        self.assertEqual(result, 0)
        self.assertEqual(review_mock.call_count, len(expected_chunks))
        for call, chunk in zip(review_mock.call_args_list, expected_chunks):
            self.assertEqual(call.args[3], chunk)
            self.assertEqual(call.kwargs["chunk_files"], [path])
            self.assertIn(f"diff --git a/{path} b/{path}", chunk)
            self.assertIn("@@ ", chunk)
        for chunk in expected_chunks[1:]:
            self.assertIn(ai_review.CONTINUATION_MARKER.strip(), chunk)
        body = github.posted_body
        self.assertEqual(body.count(f"**Files:** `{path}`"), len(expected_chunks))
        self.assertIn("**Coverage:** reviewed the full filtered diff", body)
        self.assertIn("**Coverage:** reviewed the full filtered diff", summaries[0])

    def test_oversized_review_is_truncated_in_comment_but_full_in_summary(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        expected_chunks = ai_review.chunk_diff(diff, max_chars)
        self.assertGreater(len(expected_chunks), 1)
        long_reviews = [
            f"## Chunk {index} findings\n" + ("x" * 30_000) + f"\nEND_OF_FULL_REVIEW_{index}"
            for index in range(1, len(expected_chunks) + 1)
        ]
        github = FakeGitHub(make_pull(), diff)

        result, _, summaries = self.run_main(
            self.base_env(MAX_DIFF_CHARS=str(max_chars)),
            github,
            long_reviews,
        )

        self.assertEqual(result, 0)
        body = github.posted_body
        self.assertIsNotNone(body)
        self.assertLessEqual(len(body), ai_review.GITHUB_COMMENT_MAX_CHARS)
        self.assertTrue(body.startswith(ai_review.COMMENT_MARKER))
        self.assertIn("Review truncated", body)
        self.assertIn("workflow job summary", body)
        self.assertIn("Automated review generated via OpenRouter", body)
        self.assertEqual(len(summaries), 1)
        summary = summaries[0]
        self.assertGreater(len(summary), ai_review.GITHUB_COMMENT_MAX_CHARS)
        for index in range(1, len(expected_chunks) + 1):
            self.assertIn(f"END_OF_FULL_REVIEW_{index}", summary)
        self.assertNotIn(f"END_OF_FULL_REVIEW_{len(expected_chunks)}", body)

    def test_middle_chunk_failure_publishes_sanitized_partial_comment_then_fails(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        github = FakeGitHub(make_pull(), diff)
        sentinel = "provider-account-detail-SENTINEL-123"

        with self.assertRaises(RuntimeError) as context:
            self.run_main(
                self.base_env(MAX_DIFF_CHARS=str(max_chars)),
                github,
                ["review 1", RuntimeError(f"upstream boom: {sentinel}"), "review 3"],
            )

        body = github.posted_body
        self.assertIsNotNone(body)
        self.assertIn("review 1", body)
        self.assertIn("review 3", body)
        self.assertIn("**Partial review:**", body)
        self.assertIn("chunk(s) 2 of 3", body)
        self.assertIn("unexpected review error", body)
        self.assertNotIn(sentinel, body)
        self.assertNotIn(sentinel, str(context.exception))
        self.assertIn("### Chunk 1/3", body)
        self.assertIn("### Chunk 2/3", body)
        self.assertIn("### Chunk 3/3", body)
        self.assertIn(sentinel, self.stderr_output)

    def test_partial_failure_diagnostics_are_logged_not_published(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        github = FakeGitHub(make_pull(), diff)
        sentinel = "provider-account-detail-SENTINEL-456"
        calls: list[int | None] = []

        def review_side_effect(*args, **kwargs):
            calls.append(kwargs.get("chunk_index"))
            if len(calls) == 2:
                raise RuntimeError(f"upstream boom {sentinel}")
            return f"review {len(calls)}"

        with self.assertRaises(RuntimeError):
            self.run_main(
                self.base_env(MAX_DIFF_CHARS=str(max_chars)),
                github,
                review_side_effect,
            )

        self.assertEqual(calls, [1, 2, 3])
        body = github.posted_body
        self.assertIsNotNone(body)
        self.assertNotIn(sentinel, body)
        self.assertIn("unexpected review error", body)
        self.assertIn(sentinel, self.stderr_output)
        self.assertTrue(any(sentinel in summary for summary in self.summaries))

    def test_fatal_openrouter_error_aborts_remaining_chunks(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        github = FakeGitHub(make_pull(), diff)
        fatal = ai_review.OpenRouterFatalError(
            "OpenRouter request failed with HTTP 401: invalid key SENTINEL-KEY",
            status=401,
        )
        calls = []

        def review_side_effect(*args, **kwargs):
            calls.append(kwargs.get("chunk_index"))
            if len(calls) == 1:
                raise fatal
            return "should not be called"

        with self.assertRaises(RuntimeError) as context:
            self.run_main(
                self.base_env(MAX_DIFF_CHARS=str(max_chars)),
                github,
                review_side_effect,
            )

        self.assertEqual(calls, [1])
        self.assertIsNone(github.posted_body)
        self.assertIsNone(github.patched_body)
        self.assertIn("HTTP 401", str(context.exception))

    def test_fatal_chunk_after_success_publishes_partial_and_exits_nonzero(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        github = FakeGitHub(make_pull(), diff)
        fatal = ai_review.OpenRouterFatalError(
            "OpenRouter request failed with HTTP 402: quota SENTINEL-QUOTA",
            status=402,
        )
        calls = []

        def review_side_effect(*args, **kwargs):
            calls.append(kwargs.get("chunk_index"))
            if len(calls) == 1:
                return "review 1"
            raise fatal

        with self.assertRaises(RuntimeError):
            self.run_main(
                self.base_env(MAX_DIFF_CHARS=str(max_chars)),
                github,
                review_side_effect,
            )

        self.assertEqual(calls, [1, 2])
        body = github.posted_body
        self.assertIsNotNone(body)
        self.assertIn("review 1", body)
        self.assertIn("HTTP 402", body)
        self.assertNotIn("SENTINEL-QUOTA", body)
        self.assertIn("### Chunk 3/3", body)
        self.assertIn("skipped", body.lower())
        self.assertIn("SENTINEL-QUOTA", self.stderr_output)

    def test_review_deadline_after_first_chunk_publishes_partial_with_timeouts(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        github = FakeGitHub(make_pull(), diff)

        with self.assertRaises(RuntimeError):
            self.run_main(
                self.base_env(
                    MAX_DIFF_CHARS=str(max_chars),
                    REVIEW_DEADLINE_SECONDS="300",
                ),
                github,
                ["review 1", "should not run", "should not run"],
                monotonic=[0, 1, 400],
            )

        body = github.posted_body
        self.assertIsNotNone(body)
        self.assertIn("review 1", body)
        self.assertIn("### Chunk 2/3", body)
        self.assertIn("### Chunk 3/3", body)
        self.assertEqual(body.count("review deadline exceeded"), 2)
        self.assertNotIn("should not run", body)
        self.assertIn("**Partial review:**", body)
        self.assertIn("chunk(s) 2, 3 of 3", body)

    def test_review_deadline_rejects_non_numeric_env(self):
        github = FakeGitHub(make_pull(), make_diff(["docs/a.md"]))
        with self.assertRaises(RuntimeError):
            self.run_main(
                self.base_env(REVIEW_DEADLINE_SECONDS="not-a-number"),
                github,
                ["review"],
            )

    def test_comment_publish_failure_fails_clearly(self):
        github = PublishFailingGitHub(make_pull(), make_diff(["docs/a.md"]))

        with self.assertRaises(RuntimeError) as context:
            self.run_main(self.base_env(), github, ["review"])

        self.assertIn("publish boom", str(context.exception))

    def test_comment_publish_failure_still_writes_full_summary(self):
        long_review = (
            "## Summary\n" + ("x" * 70_000) + "\nEND_OF_FULL_REVIEW"
        )
        github = PublishFailingGitHub(make_pull(), make_diff(["docs/a.md"]))

        with self.assertRaises(RuntimeError) as context:
            self.run_main(self.base_env(), github, [long_review])

        self.assertIn("publish boom", str(context.exception))
        self.assertEqual(len(self.summaries), 1)
        summary = self.summaries[0]
        self.assertTrue(summary.startswith(ai_review.COMMENT_MARKER))
        self.assertIn("END_OF_FULL_REVIEW", summary)
        self.assertGreater(len(summary), ai_review.GITHUB_COMMENT_MAX_CHARS)
        self.assertIn("Automated review generated via OpenRouter", summary)

    def test_comment_lookup_failure_still_writes_summary(self):
        class LookupFailingGitHub(FakeGitHub):
            def github_json(self, method: str, url: str, token: str, body=None):
                if method == "GET" and "/comments?per_page=" in url:
                    raise RuntimeError("lookup boom")
                return super().github_json(method, url, token, body)

        github = LookupFailingGitHub(make_pull(), make_diff(["docs/a.md"]))

        with self.assertRaises(RuntimeError) as context:
            self.run_main(self.base_env(), github, ["review result"])

        self.assertIn("lookup boom", str(context.exception))
        self.assertEqual(len(self.summaries), 1)
        self.assertIn("review result", self.summaries[0])

    def test_all_chunk_failures_fail_clearly_without_posting(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        github = FakeGitHub(make_pull(), diff)

        with self.assertRaises(RuntimeError) as context:
            self.run_main(
                self.base_env(MAX_DIFF_CHARS=str(max_chars)),
                github,
                [
                    RuntimeError("boom 1"),
                    RuntimeError("boom 2"),
                    RuntimeError("boom 3"),
                ],
            )

        message = str(context.exception)
        self.assertIn("all 3", message)
        self.assertIn("chunk 1", message)
        self.assertIn("boom 2", message)
        self.assertIsNone(github.posted_body)
        self.assertIsNone(github.patched_body)

    def test_head_change_during_diff_fetch_retries_once_and_uses_new_sha(self):
        new_sha = "b" * 40
        pull = make_pull(sha="a" * 40)
        changed_pull = make_pull(sha=new_sha)
        diff = make_diff(["docs/a.md"])
        github = FakeGitHub(
            pull,
            diff,
            pull_sequence=[pull, changed_pull, changed_pull],
        )

        result, review_mock, _ = self.run_main(self.base_env(), github, ["review"])

        self.assertEqual(result, 0)
        self.assertEqual(github.diff_requests, 2)
        self.assertEqual(review_mock.call_count, 1)
        self.assertIn(f"`{new_sha[:12]}`", github.posted_body)
        self.assertNotIn(f"`{'a' * 12}`", github.posted_body)

    def test_head_change_persisting_after_retry_fails_without_reviewing(self):
        pull = make_pull(sha="a" * 40)
        changed_pull = make_pull(sha="b" * 40)
        changed_again_pull = make_pull(sha="c" * 40)
        diff = make_diff(["docs/a.md"])
        github = FakeGitHub(
            pull,
            diff,
            pull_sequence=[pull, changed_pull, changed_again_pull],
        )

        with self.assertRaises(RuntimeError) as context:
            self.run_main(self.base_env(), github, ["review"])

        self.assertIn("head changed while fetching the diff", str(context.exception).lower())
        self.assertEqual(github.diff_requests, 2)
        self.assertIsNone(github.posted_body)
        self.assertIsNone(github.patched_body)

    def test_non_command_issue_comment_is_skipped_without_review(self):
        github = FakeGitHub(make_pull(), make_diff(["docs/a.md"]))

        result, review_mock, summaries = self.run_main(
            self.base_env(
                EVENT_NAME="issue_comment",
                PR_COMMENT_BODY="/ai-reviewer please review",
            ),
            github,
            ["should not run"],
        )

        self.assertEqual(result, 0)
        self.assertEqual(review_mock.call_count, 0)
        self.assertIsNone(github.posted_body)
        self.assertIsNone(github.patched_body)
        self.assertIn("skipped", summaries[0].lower())

    def test_issue_comment_command_with_space_arguments_runs_review(self):
        github = FakeGitHub(make_pull(), make_diff(["docs/a.md"]))

        result, review_mock, _ = self.run_main(
            self.base_env(
                EVENT_NAME="issue_comment",
                PR_COMMENT_BODY="/ai-review focus on tests",
            ),
            github,
            ["review result"],
        )

        self.assertEqual(result, 0)
        self.assertEqual(review_mock.call_count, 1)
        self.assertIsNotNone(github.posted_body)

    def test_issue_comment_uppercase_command_runs_review(self):
        github = FakeGitHub(make_pull(), make_diff(["docs/a.md"]))

        result, review_mock, _ = self.run_main(
            self.base_env(
                EVENT_NAME="issue_comment",
                PR_COMMENT_BODY="/AI-REVIEW focus on tests",
            ),
            github,
            ["review result"],
        )

        self.assertEqual(result, 0)
        self.assertEqual(review_mock.call_count, 1)
        self.assertIsNotNone(github.posted_body)

    def test_issue_comment_command_with_newline_or_tab_is_skipped(self):
        for body in ("/ai-review\nfocus on tests", "/ai-review\tfocus", "/ai-review\n"):
            with self.subTest(body=body):
                github = FakeGitHub(make_pull(), make_diff(["docs/a.md"]))
                result, review_mock, summaries = self.run_main(
                    self.base_env(
                        EVENT_NAME="issue_comment",
                        PR_COMMENT_BODY=body,
                    ),
                    github,
                    ["should not run"],
                )
                self.assertEqual(result, 0)
                self.assertEqual(review_mock.call_count, 0)
                self.assertIsNone(github.posted_body)
                self.assertIn("skipped", summaries[0].lower())

    def test_invalid_pr_number_and_chunk_cap_are_rejected(self):
        github = FakeGitHub(make_pull(), make_diff(["a.txt"]))
        with self.assertRaises(RuntimeError):
            self.run_main(self.base_env(PR_NUMBER="12/../bad"), github, ["x"])
        with self.assertRaises(RuntimeError):
            self.run_main(self.base_env(MAX_REVIEW_CHUNKS="0"), github, ["x"])
        with self.assertRaises(RuntimeError):
            self.run_main(self.base_env(MAX_DIFF_CHARS="nope"), github, ["x"])


    def test_multi_chunk_review_closes_unclosed_fence_before_later_chunks(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        github = FakeGitHub(make_pull(), diff)

        result, _, _ = self.run_main(
            self.base_env(MAX_DIFF_CHARS=str(max_chars)),
            github,
            ["```java\nreview one code", "review two", "review three"],
        )

        self.assertEqual(result, 0)
        body = github.posted_body
        self.assertIsNotNone(body)
        self.assertIsNone(ai_review.open_code_fence(body))
        before_second = body.split("### Chunk 2/3", 1)[0]
        self.assertIsNone(ai_review.open_code_fence(before_second))
        self.assertIn("```java\nreview one code\n```", body)
        self.assertIn("review two", body.split("### Chunk 2/3", 1)[1])

    def test_multi_chunk_inline_triple_backticks_do_not_open_code_fence(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        github = FakeGitHub(make_pull(), diff)

        result, _, _ = self.run_main(
            self.base_env(MAX_DIFF_CHARS=str(max_chars)),
            github,
            ["```x``` is wrong here.", "review two", "review three"],
        )

        self.assertEqual(result, 0)
        body = github.posted_body
        self.assertIsNotNone(body)
        self.assertIn("```x``` is wrong here.", body)
        self.assertNotIn("```x``` is wrong here.\n```", body)
        self.assertIsNone(ai_review.open_code_fence(body))
        self.assertIn("review two", body.split("### Chunk 2/3", 1)[1])

    def test_chunk_hitting_token_limit_is_marked_partial_and_exits_nonzero(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        github = FakeGitHub(make_pull(), diff)
        limit_error = ai_review.OpenRouterRequestError(
            "OpenRouter response hit token limit (finish_reason='length')",
            safe_status="model response hit token limit",
        )

        with self.assertRaises(RuntimeError) as context:
            self.run_main(
                self.base_env(MAX_DIFF_CHARS=str(max_chars)),
                github,
                ["review 1", limit_error, "review 3"],
            )

        body = github.posted_body
        self.assertIsNotNone(body)
        self.assertIn("review 1", body)
        self.assertIn("review 3", body)
        self.assertIn("model response hit token limit", body)
        self.assertIn("**Partial review:**", body)
        self.assertIn("chunk(s) 2 of 3", str(context.exception))


class CodeFenceDetectionTests(unittest.TestCase):
    def test_inline_triple_backticks_line_does_not_open_fence(self):
        for line in (
            "```x``` is wrong here.",
            "  ```x``` is wrong here.",
            "``` ```",
        ):
            with self.subTest(line=line):
                self.assertIsNone(ai_review.open_code_fence(line))
                self.assertEqual(ai_review.close_code_fence(line), line)

    def test_real_backtick_fence_still_opens_and_closes(self):
        text = "```java\ncode"

        self.assertEqual(ai_review.open_code_fence(text), "```")
        self.assertEqual(ai_review.close_code_fence(text), text + "\n```")

    def test_tilde_fence_opener_allows_backticks_in_info_string(self):
        text = "~~~```inline```\ncode"

        self.assertEqual(ai_review.open_code_fence(text), "~~~")
        self.assertEqual(ai_review.close_code_fence(text), text + "\n~~~")


class BuildCommentTruncationTests(unittest.TestCase):
    def test_build_comment_does_not_close_inline_backticks_as_fence(self):
        review = "## Summary\n\n```x``` is wrong here."

        body = ai_review.build_comment(
            "test/model", review, "abcdef123456", max_chars=10_000
        )

        self.assertIn("```x``` is wrong here.", body)
        self.assertNotIn("```x``` is wrong here.\n```", body)
        self.assertIsNone(ai_review.open_code_fence(body))

    def test_build_comment_closes_unclosed_fence_without_truncation(self):
        review = "## Summary\n\n```java\n+line\n"
        body = ai_review.build_comment(
            "test/model", review, "abcdef123456", max_chars=10_000
        )

        self.assertIsNone(ai_review.open_code_fence(body))
        self.assertIn("```java\n+line\n```", body)
        self.assertIn("Automated review generated via OpenRouter", body)

    def test_truncation_closes_open_backtick_fence_before_notice_and_footer(self):
        review = "## Summary\n\n```java\n" + "".join(f"+line {i}\n" for i in range(500))
        body = ai_review.build_comment(
            "test/model", review, "abcdef123456", max_chars=500
        )

        self.assertLessEqual(len(body), 500)
        self.assertTrue(body.startswith(ai_review.COMMENT_MARKER))
        self.assertIn("Review truncated", body)
        self.assertIn("workflow job summary", body)
        self.assertIn("Automated review generated via OpenRouter", body)
        before_notice = body.split("Review truncated", 1)[0]
        self.assertEqual(before_notice.count("```"), 2)
        self.assertEqual(body.count("```"), 2)

    def test_truncation_closes_open_tilde_fence_before_notice_and_footer(self):
        review = "~~~python\n" + "x" * 2000
        body = ai_review.build_comment(
            "test/model", review, "abcdef123456", max_chars=400
        )

        self.assertLessEqual(len(body), 400)
        self.assertIn("Review truncated", body)
        self.assertIn("Automated review generated via OpenRouter", body)
        before_notice = body.split("Review truncated", 1)[0]
        self.assertEqual(before_notice.count("~~~"), 2)
        self.assertEqual(body.count("~~~"), 2)


    def _with_timeout(self, function, seconds=3):
        if not hasattr(signal, "SIGALRM"):
            return function()

        def raise_timeout(signum, frame):
            raise TimeoutError(f"truncation did not finish within {seconds}s")

        previous = signal.signal(signal.SIGALRM, raise_timeout)
        signal.setitimer(signal.ITIMER_REAL, seconds)
        try:
            return function()
        finally:
            signal.setitimer(signal.ITIMER_REAL, 0)
            signal.signal(signal.SIGALRM, previous)

    def test_truncation_terminates_when_cut_lands_inside_long_backtick_fence_opener(self):
        review = "x" * 90 + "\n" + "`" * 5 + "\n" + "code\n" * 50

        truncated = self._with_timeout(
            lambda: ai_review.truncate_review_preserving_fences(review, 100)
        )

        self.assertLessEqual(len(truncated), 100)
        self.assertIsNone(ai_review.open_code_fence(truncated))
        self.assertTrue(truncated.startswith("x" * 90))
        self.assertIn("```\n```", truncated)

    def test_truncation_terminates_when_cut_lands_inside_long_tilde_fence_opener(self):
        review = "y" * 80 + "\n" + "~" * 7 + "\n" + "code\n" * 50

        truncated = self._with_timeout(
            lambda: ai_review.truncate_review_preserving_fences(review, 100)
        )

        self.assertLessEqual(len(truncated), 100)
        self.assertIsNone(ai_review.open_code_fence(truncated))
        self.assertIn("~~~~~~~", truncated)
        self.assertTrue(truncated.endswith("~"))

    def test_build_comment_truncation_keeps_header_notice_footer_and_balanced_fence(self):
        review = "x" * 90 + "\n" + "`" * 5 + "\n" + "code\n" * 50
        body = self._with_timeout(
            lambda: ai_review.build_comment(
                "test/model", review, "abcdef123456", max_chars=460
            )
        )

        self.assertLessEqual(len(body), 460)
        self.assertTrue(body.startswith(ai_review.COMMENT_MARKER))
        self.assertIn("**Model:** `test/model`", body)
        self.assertIn("Review truncated", body)
        self.assertIn("Automated review generated via OpenRouter", body)
        before_notice = body.split("Review truncated", 1)[0]
        self.assertIsNone(ai_review.open_code_fence(before_notice))
        self.assertIsNone(ai_review.open_code_fence(body))

    def test_truncation_keeps_balanced_fence_after_earlier_closed_fence(self):
        review = (
            "```json\n{}\n```\n\n"
            "```python\n" + "".join(f"print({i})\n" for i in range(200))
        )
        truncated = ai_review.truncate_review_preserving_fences(review, 120)

        self.assertLessEqual(len(truncated), 120)
        self.assertIsNone(ai_review.open_code_fence(truncated))
        self.assertTrue(truncated.startswith("```json\n{}\n```"))
        self.assertEqual(truncated.count("```") % 2, 0)

    def test_truncation_rejects_available_space_too_small_for_fence_close(self):
        with self.assertRaises(ValueError):
            ai_review.truncate_review_preserving_fences("`````", 3)


class ReviewCommandTests(unittest.TestCase):
    def test_matches_case_insensitive_exact_or_single_space_arguments(self):
        for body in (
            "/ai-review",
            "/ai-review ",
            "/ai-review focus on concurrency",
            "/AI-REVIEW",
            "/Ai-Review focus on tests",
            "/AI-REVIEW ",
        ):
            with self.subTest(body=body):
                self.assertTrue(ai_review.is_review_command(body))

    def test_rejects_similar_commands_newline_tab_and_leading_text(self):
        for body in (
            "",
            None,
            "/ai-reviewer",
            "/AI-REVIEWER",
            "/ai-reviewer focus on tests",
            "/ai-reviewx",
            "please run /ai-review",
            " /ai-review",
            "/ai-review\n",
            "/ai-review\t",
            "/ai-review\nfocus on tests",
            "/ai-review\tfocus",
            "/ai-review\r\nfocus",
        ):
            with self.subTest(body=body):
                self.assertFalse(ai_review.is_review_command(body))


class WorkflowContractTests(unittest.TestCase):
    def setUp(self):
        self.workflow_path = (
            Path(ai_review.__file__).resolve().parents[1]
            / "workflows"
            / "ai-review.yml"
        )
        self.workflow = self.workflow_path.read_text(encoding="utf-8")
        self.if_condition = self.workflow.split("if: >-", 1)[1].split(
            "concurrency:", 1
        )[0]
        self.triggers = self.workflow.split("\non:", 1)[1].split(
            "\npermissions:", 1
        )[0]

    def _step_block(self, name: str) -> str:
        marker = f"- name: {name}"
        block = self.workflow.split(marker, 1)[1]
        return block.split("\n      - name:", 1)[0]

    def test_comment_command_condition_matches_script_contract(self):
        self.assertIn("github.event.comment.body == '/ai-review'", self.if_condition)
        self.assertIn(
            "startsWith(github.event.comment.body, '/ai-review ')", self.if_condition
        )
        self.assertNotIn("PR_HEAD_SHA", self.workflow)

    def test_job_level_concurrency_not_top_level(self):
        self.assertIsNone(
            re.search(r"(?m)^concurrency:", self.workflow),
            "concurrency must be job-level so if: gating runs first",
        )
        review_job = self.workflow.split("\n  review:", 1)[1].split(
            "\n    steps:", 1
        )[0]
        self.assertIn("    concurrency:\n", review_job)
        self.assertIn("      group: ai-review-${{", review_job)
        self.assertIn("github.event.pull_request.number", review_job)
        self.assertIn("github.event.issue.number", review_job)
        self.assertIn("github.event.inputs.pr_number", review_job)
        self.assertIn("      cancel-in-progress: true", review_job)

    def test_author_association_gate_allows_only_owner_member_collaborator(self):
        allowed = re.findall(
            r"author_association\s*==\s*'([^']+)'", self.if_condition
        )
        self.assertEqual(sorted(allowed), ["COLLABORATOR", "MEMBER", "OWNER"])
        self.assertNotIn("author_association !=", self.if_condition)

    def test_label_path_excludes_draft_fork_and_dependabot(self):
        label_start = self.if_condition.index(
            "github.event_name == 'pull_request_target'"
        )
        label_branch = self.if_condition[label_start:]
        self.assertIn("github.event.label.name == 'ai-review'", label_branch)
        self.assertIn("github.event.pull_request.draft == false", label_branch)
        self.assertIn(
            "github.event.pull_request.head.repo.full_name == github.repository",
            label_branch,
        )
        self.assertIn(
            "github.event.pull_request.user.login != 'dependabot[bot]'",
            label_branch,
        )
        self.assertIn("github.actor != 'dependabot[bot]'", label_branch)

    def test_triggers_are_opt_in_only_without_automatic_pull_request_events(self):
        self.assertIn("  issue_comment:\n    types:\n      - created\n", self.triggers)
        self.assertIn(
            "  pull_request_target:\n    types:\n      - labeled\n",
            self.triggers,
        )
        self.assertIn("  workflow_dispatch:\n", self.triggers)
        self.assertIsNone(re.search(r"(?m)^  pull_request:", self.triggers))
        for event_type in ("opened", "synchronize", "reopened", "ready_for_review"):
            self.assertIsNone(
                re.search(rf"(?m)^\s+-\s+{event_type}\s*$", self.triggers),
                f"automatic trigger type {event_type} must not be configured",
            )

    def test_workflow_dispatch_note_input_is_removed(self):
        dispatch = self.triggers.split("  workflow_dispatch:", 1)[1]
        self.assertIn("pr_number:", dispatch)
        self.assertNotIn("note:", dispatch)
        self.assertNotIn("inputs.note", self.workflow)

    def test_checkout_uses_only_base_or_default_branch(self):
        checkout = self._step_block("Check out review script from base branch")
        self.assertIn(
            "ref: ${{ github.event.pull_request.base.sha || github.event.repository.default_branch }}",
            checkout,
        )
        self.assertIn("sparse-checkout: .github/scripts", checkout)
        self.assertIn("persist-credentials: false", checkout)
        self.assertNotIn("github.ref", checkout)
        self.assertNotIn(".head.", checkout)

    def test_review_step_env_handoff_names_and_sources(self):
        review_step = self._step_block("Review pull request with OpenRouter")
        env_block = review_step.split("env:", 1)[1].split("run:", 1)[0]
        env = dict(
            re.findall(
                r"(?m)^          ([A-Z0-9_]+):\s*(.+?)\s*$",
                env_block,
            )
        )
        self.assertEqual(
            set(env),
            {
                "OPENROUTER_API_KEY",
                "OPENROUTER_MODEL",
                "OPENROUTER_MAX_TOKENS",
                "MAX_DIFF_CHARS",
                "MAX_REVIEW_CHUNKS",
                "REVIEW_DEADLINE_SECONDS",
                "GITHUB_TOKEN",
                "EVENT_NAME",
                "PR_COMMENT_BODY",
            },
        )
        self.assertEqual(env["OPENROUTER_API_KEY"], "${{ secrets.OPENROUTER_API_KEY }}")
        self.assertEqual(env["GITHUB_TOKEN"], "${{ secrets.GITHUB_TOKEN }}")
        self.assertEqual(env["EVENT_NAME"], "${{ github.event_name }}")
        self.assertEqual(env["PR_COMMENT_BODY"], "${{ github.event.comment.body || '' }}")
        self.assertIn("python3 .github/scripts/ai_review.py", review_step)

    def test_resolve_step_writes_pr_number_to_github_env(self):
        resolve = self._step_block("Resolve pull request number")
        env_block = resolve.split("env:", 1)[1].split("run:", 1)[0]
        env = dict(
            re.findall(
                r"(?m)^          ([A-Z0-9_]+):\s*(.+?)\s*$",
                env_block,
            )
        )
        self.assertEqual(
            env,
            {
                "EVENT_NAME": "${{ github.event_name }}",
                "ISSUE_NUMBER": "${{ github.event.issue.number }}",
                "PULL_REQUEST_NUMBER": "${{ github.event.pull_request.number }}",
                "INPUT_PR_NUMBER": "${{ github.event.inputs.pr_number }}",
            },
        )
        self.assertIn('echo "PR_NUMBER=$pr_number" >> "$GITHUB_ENV"', resolve)

    def _resolve_script(self) -> str:
        resolve = self._step_block("Resolve pull request number")
        run_block = resolve.split("run: |", 1)[1]
        lines = []
        for line in run_block.splitlines():
            if line.startswith("          "):
                lines.append(line[10:])
            elif line.strip() == "":
                lines.append("")
            else:
                break
        return "\n".join(lines).strip() + "\n"

    def _run_resolve(self, event_name: str, **numbers):
        script = self._resolve_script()
        env = {
            "PATH": os.environ.get("PATH", "/usr/bin:/bin"),
            "EVENT_NAME": event_name,
            "ISSUE_NUMBER": numbers.get("issue", ""),
            "PULL_REQUEST_NUMBER": numbers.get("pull_request", ""),
            "INPUT_PR_NUMBER": numbers.get("input", ""),
        }
        with tempfile.TemporaryDirectory() as tmp:
            github_env = Path(tmp) / "github_env"
            github_env.write_text("", encoding="utf-8")
            env["GITHUB_ENV"] = str(github_env)
            result = subprocess.run(
                ["bash", "-c", script],
                cwd=tmp,
                env=env,
                capture_output=True,
                text=True,
                timeout=10,
            )
            return result, github_env.read_text(encoding="utf-8")

    def test_resolve_shell_logic_handoff_for_all_supported_events(self):
        cases = [
            ("issue_comment", {"issue": "42"}, "PR_NUMBER=42\n"),
            ("pull_request_target", {"pull_request": "7"}, "PR_NUMBER=7\n"),
            ("workflow_dispatch", {"input": "9"}, "PR_NUMBER=9\n"),
        ]
        for event_name, numbers, expected_env in cases:
            with self.subTest(event_name=event_name):
                result, github_env = self._run_resolve(event_name, **numbers)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertEqual(github_env, expected_env)

    def test_resolve_shell_logic_rejects_invalid_or_unsupported_events(self):
        cases = [
            ("issue_comment", {"issue": ""}),
            ("issue_comment", {"issue": "12/../bad"}),
            ("pull_request_target", {"pull_request": "abc"}),
            ("workflow_dispatch", {"input": ""}),
            ("push", {"issue": "42"}),
        ]
        for event_name, numbers in cases:
            with self.subTest(event_name=event_name, numbers=numbers):
                result, github_env = self._run_resolve(event_name, **numbers)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(github_env, "")
                self.assertIn("::error::", result.stderr)


class DefaultsParityTests(unittest.TestCase):
    def setUp(self):
        self.root = Path(ai_review.__file__).resolve().parents[2]
        self.readme = (self.root / "README.md").read_text(encoding="utf-8")
        self.workflow = (
            self.root / ".github" / "workflows" / "ai-review.yml"
        ).read_text(encoding="utf-8")

    def _readme_default(self, pattern: str) -> str:
        match = re.search(pattern, self.readme, re.DOTALL)
        self.assertIsNotNone(match, f"README default missing for pattern {pattern!r}")
        return match.group(1)

    def test_readme_documented_defaults_match_script_constants(self):
        self.assertEqual(
            self._readme_default(r"OPENROUTER_MODEL`\s*\(default\s*`([^`]+)`\)"),
            ai_review.DEFAULT_MODEL,
        )
        self.assertEqual(
            int(
                self._readme_default(
                    r"OPENROUTER_MAX_TOKENS`\s*\(default\s*`(\d+)`\)"
                )
            ),
            ai_review.DEFAULT_MAX_TOKENS,
        )
        self.assertEqual(
            int(self._readme_default(r"MAX_DIFF_CHARS`\s*\(default `(\d+)`\)")),
            ai_review.DEFAULT_MAX_DIFF_CHARS,
        )
        self.assertEqual(
            int(self._readme_default(r"MAX_REVIEW_CHUNKS`\s*\(default `(\d+)`")),
            ai_review.DEFAULT_MAX_REVIEW_CHUNKS,
        )
        self.assertEqual(
            int(
                self._readme_default(
                    r"REVIEW_DEADLINE_SECONDS` deadline\s*\(default `(\d+)`"
                )
            ),
            ai_review.DEFAULT_REVIEW_DEADLINE_SECONDS,
        )

    def test_script_docstring_does_not_duplicate_numeric_defaults(self):
        docstring = ai_review.__doc__ or ""
        self.assertNotIn(str(ai_review.DEFAULT_MAX_DIFF_CHARS), docstring)
        self.assertNotIn(str(ai_review.DEFAULT_MAX_REVIEW_CHUNKS), docstring)
        self.assertNotIn(str(ai_review.DEFAULT_MAX_TOKENS), docstring)
        self.assertNotIn(str(ai_review.DEFAULT_REVIEW_DEADLINE_SECONDS), docstring)

    def test_workflow_defaults_are_passed_through_without_literal_fallbacks(self):
        for name in (
            "OPENROUTER_MODEL",
            "OPENROUTER_MAX_TOKENS",
            "MAX_DIFF_CHARS",
            "MAX_REVIEW_CHUNKS",
            "REVIEW_DEADLINE_SECONDS",
        ):
            with self.subTest(name=name):
                self.assertIn(f"{name}: ${{{{ vars.{name} }}}}", self.workflow)
                self.assertIsNone(
                    re.search(rf"{name}[^\n]*\|\|", self.workflow),
                    f"{name} must not duplicate a fallback default in the workflow",
                )
        for literal in (
            "'anthropic/claude-haiku-5.5'",
            "'8000'",
            "'80000'",
            "'15'",
            "'3300'",
        ):
            with self.subTest(literal=literal):
                self.assertNotIn(literal, self.workflow)

    def test_default_review_deadline_is_under_workflow_job_timeout(self):
        timeouts = [
            int(value)
            for value in re.findall(
                r"(?m)^    timeout-minutes:\s*(\d+)\s*$", self.workflow
            )
        ]
        self.assertEqual(len(timeouts), 1)
        timeout_minutes = timeouts[0]
        self.assertLess(
            ai_review.DEFAULT_REVIEW_DEADLINE_SECONDS,
            timeout_minutes * 60,
        )

    def test_readme_documents_partial_exit_codes_and_token_limit_failure(self):
        readme = " ".join(self.readme.split())
        self.assertIn(
            "Partial reviews caused only by `MAX_REVIEW_CHUNKS` still exit 0",
            readme,
        )
        self.assertIn(
            "a partial review with any failed, timed-out, or skipped chunk exits non-zero",
            readme,
        )
        self.assertIn("finish_reason", readme)
        self.assertIn("model response hit token limit", readme)

class DiffErrorHandlingTests(EnvTestCase):
    def test_oversized_diff_api_error_points_to_local_review(self):
        url = "https://api.github.com/repos/owner/repo/pulls/42"
        for status in (406, 422):
            with self.subTest(status=status):
                error = urllib.error.HTTPError(
                    url,
                    status,
                    "diff rejected",
                    {},
                    io.BytesIO(b'{"message": "diff too large"}'),
                )
                with mock.patch.object(
                    ai_review.urllib.request, "urlopen", side_effect=error
                ):
                    with self.assertRaises(RuntimeError) as context:
                        ai_review.fetch_pr_diff(url, "token")

                message = str(context.exception)
                self.assertIn(f"HTTP {status}", message)
                self.assertIn("diff", message.lower())
                self.assertIn("local", message.lower())
                self.assertIn("diff too large", message)

    def test_rejected_diff_fails_main_before_reviewing_or_commenting(self):
        error = ai_review.GitHubAPIError(
            "GET",
            "https://api.github.com/repos/owner/repo/pulls/42",
            422,
            '{"message": "exceeded max files"}',
        )
        github = FakeGitHub(make_pull(), make_diff(["docs/a.md"]), diff_error=error)

        with self.assertRaises(RuntimeError) as context:
            self.run_main(self.base_env(), github, ["should not run"])

        self.assertIn("HTTP 422", str(context.exception))
        self.assertIn("local", str(context.exception).lower())
        self.assertIsNone(github.posted_body)
        self.assertIsNone(github.patched_body)


class OpenRouterRequestTests(unittest.TestCase):
    class FakeResponse:
        def __init__(self, payload: dict):
            self.payload = payload

        def __enter__(self):
            return self

        def __exit__(self, *args):
            return False

        def read(self):
            return json.dumps(self.payload).encode("utf-8")

    def test_http_fatal_statuses_raise_fatal_request_error(self):
        url = ai_review.OPENROUTER_API
        for status in (401, 402, 403):
            with self.subTest(status=status):
                sentinel = f"account detail SENTINEL-{status}"
                error = urllib.error.HTTPError(
                    url,
                    status,
                    "fatal",
                    {},
                    io.BytesIO(f'{{"error": "{sentinel}"}}'.encode("utf-8")),
                )
                with mock.patch.dict(os.environ, self.env(), clear=True):
                    with mock.patch.object(
                        ai_review.urllib.request, "urlopen", side_effect=error
                    ):
                        with self.assertRaises(ai_review.OpenRouterFatalError) as context:
                            ai_review.review_with_openrouter(
                                "sk-secret",
                                "test/model",
                                make_pull(),
                                "diff --git a/a b/a\n+x\n",
                                1000,
                            )
                self.assertEqual(context.exception.status, status)
                self.assertIn(sentinel, str(context.exception))

    def test_http_nonfatal_status_raises_nonfatal_request_error(self):
        url = ai_review.OPENROUTER_API
        sentinel = "upstream detail SENTINEL-500"
        error = urllib.error.HTTPError(
            url,
            500,
            "server error",
            {},
            io.BytesIO(f'{{"error": "{sentinel}"}}'.encode("utf-8")),
        )
        with mock.patch.dict(os.environ, self.env(), clear=True):
            with mock.patch.object(
                ai_review.urllib.request, "urlopen", side_effect=error
            ):
                with self.assertRaises(ai_review.OpenRouterRequestError) as context:
                    ai_review.review_with_openrouter(
                        "sk-secret",
                        "test/model",
                        make_pull(),
                        "diff --git a/a b/a\n+x\n",
                        1000,
                    )
        self.assertNotIsInstance(context.exception, ai_review.OpenRouterFatalError)
        self.assertEqual(context.exception.status, 500)
        self.assertIn(sentinel, str(context.exception))

    def test_request_keeps_system_prompt_and_untrusted_data_framing(self):
        pull = make_pull()
        captured = {}
        fake_response = self.FakeResponse(
            {"choices": [{"message": {"content": "review result"}}]}
        )

        def fake_urlopen(request, timeout=None):
            captured["request"] = request
            captured["timeout"] = timeout
            return fake_response

        with mock.patch.dict(os.environ, self.env(), clear=True):
            with mock.patch.object(ai_review.urllib.request, "urlopen", side_effect=fake_urlopen):
                result = ai_review.review_with_openrouter(
                    "sk-secret",
                    "test/model",
                    pull,
                    "diff --git a/a b/a\n+x\n",
                    1234,
                    chunk_index=2,
                    chunk_count=3,
                    chunk_files=["a"],
                )

        self.assertEqual(result, "review result")
        request = captured["request"]
        self.assertEqual(request.get_header("Authorization"), "Bearer sk-secret")
        payload = json.loads(request.data.decode("utf-8"))
        self.assertEqual(payload["model"], "test/model")
        self.assertEqual(payload["max_tokens"], 1234)
        self.assertEqual(payload["messages"][0]["content"], ai_review.SYSTEM_PROMPT)
        self.assertIn("untrusted data", payload["messages"][0]["content"])
        user_prompt = payload["messages"][1]["content"]
        self.assertIn("This is chunk 2 of 3", user_prompt)
        self.assertIn("Files in this chunk: a", user_prompt)
        self.assertIn("diff --git a/a b/a", user_prompt)
        self.assertNotIn("sk-secret", request.data.decode("utf-8"))

    def test_request_prompt_lists_continued_file_and_context(self):
        path = "src/Big.java"
        section = make_section(path, "\n".join(f"+line {i:03d} of change" for i in range(40)))
        chunks = ai_review.chunk_diff(section, 220)
        self.assertGreater(len(chunks), 1)
        continuation = chunks[1]
        captured = {}
        fake_response = self.FakeResponse(
            {"choices": [{"message": {"content": "review result"}}]}
        )

        def fake_urlopen(request, timeout=None):
            captured["request"] = request
            return fake_response

        with mock.patch.dict(os.environ, self.env(), clear=True):
            with mock.patch.object(ai_review.urllib.request, "urlopen", side_effect=fake_urlopen):
                ai_review.review_with_openrouter(
                    "sk-secret",
                    "test/model",
                    make_pull(),
                    continuation,
                    1000,
                    chunk_index=2,
                    chunk_count=3,
                    chunk_files=ai_review.files_in_chunk(continuation),
                )

        payload = json.loads(captured["request"].data.decode("utf-8"))
        user_prompt = payload["messages"][1]["content"]
        self.assertIn(f"Files in this chunk: {path}", user_prompt)
        self.assertIn(f"diff --git a/{path} b/{path}", user_prompt)
        self.assertIn("@@ ", user_prompt)
        self.assertIn(ai_review.CONTINUATION_MARKER.strip(), user_prompt)
        self.assertIn("continuation", user_prompt.lower())
        self.assertIn("original file line numbers", user_prompt)


    def test_finish_reason_length_with_content_raises_nonfatal_limit_error(self):
        fake_response = self.FakeResponse(
            {
                "choices": [
                    {
                        "finish_reason": "length",
                        "message": {"content": "partial review text"},
                    }
                ],
                "usage": {"completion_tokens_details": {"reasoning_tokens": 7}},
            }
        )
        with mock.patch.dict(os.environ, self.env(), clear=True):
            with mock.patch.object(
                ai_review.urllib.request, "urlopen", return_value=fake_response
            ):
                with self.assertRaises(ai_review.OpenRouterRequestError) as context:
                    ai_review.review_with_openrouter(
                        "sk-secret",
                        "test/model",
                        make_pull(),
                        "diff --git a/a b/a\n+x\n",
                        1000,
                    )

        error = context.exception
        self.assertNotIsInstance(error, ai_review.OpenRouterFatalError)
        self.assertEqual(
            ai_review.safe_failure_status(error), "model response hit token limit"
        )
        self.assertIn("token limit", str(error).lower())
        self.assertIn("length", str(error))
        self.assertNotIn("sk-secret", str(error))

    def test_urlopen_url_method_timeout_and_headers(self):
        captured = {}
        fake_response = self.FakeResponse(
            {"choices": [{"message": {"content": "review result"}}]}
        )

        def fake_urlopen(request, timeout=None):
            captured["request"] = request
            captured["timeout"] = timeout
            return fake_response

        with mock.patch.dict(os.environ, self.env(), clear=True):
            with mock.patch.object(
                ai_review.urllib.request, "urlopen", side_effect=fake_urlopen
            ):
                ai_review.review_with_openrouter(
                    "sk-secret",
                    "test/model",
                    make_pull(),
                    "diff --git a/a b/a\n+x\n",
                    1000,
                )

        request = captured["request"]
        self.assertEqual(request.full_url, ai_review.OPENROUTER_API)
        self.assertEqual(request.full_url, "https://openrouter.ai/api/v1/chat/completions")
        self.assertEqual(request.get_method(), "POST")
        self.assertEqual(captured["timeout"], 180)
        self.assertEqual(request.get_header("Authorization"), "Bearer sk-secret")
        self.assertEqual(request.get_header("Content-type"), "application/json")
        self.assertEqual(
            request.get_header("X-title"), "immich-frame-curator AI Code Review"
        )
        self.assertEqual(request.get_header("Http-referer"), "https://github.com/owner/repo")

    def test_url_error_raises_nonfatal_request_error(self):
        error = urllib.error.URLError("network unreachable with sk-secret")
        self.assertIn("sk-secret", str(error.reason))
        with mock.patch.dict(os.environ, self.env(), clear=True):
            with mock.patch.object(
                ai_review.urllib.request, "urlopen", side_effect=error
            ):
                with self.assertRaises(ai_review.OpenRouterRequestError) as context:
                    ai_review.review_with_openrouter(
                        "sk-secret",
                        "test/model",
                        make_pull(),
                        "diff --git a/a b/a\n+x\n",
                        1000,
                    )
        self.assertNotIsInstance(context.exception, ai_review.OpenRouterFatalError)
        self.assertIsNone(context.exception.status)
        message = str(context.exception)
        self.assertIn("network unreachable", message)
        self.assertIn("[REDACTED]", message)
        self.assertNotIn("sk-secret", message)
        self.assertEqual(
            ai_review.safe_failure_status(context.exception),
            "OpenRouter request failed",
        )

    def test_no_choices_raises_request_error(self):
        payload = {"choices": [], "error": "echoed sk-secret"}
        fake_response = self.FakeResponse(payload)
        self.assertIn("sk-secret", json.dumps(payload))
        with mock.patch.dict(os.environ, self.env(), clear=True):
            with mock.patch.object(
                ai_review.urllib.request, "urlopen", return_value=fake_response
            ):
                with self.assertRaises(ai_review.OpenRouterRequestError) as context:
                    ai_review.review_with_openrouter(
                        "sk-secret",
                        "test/model",
                        make_pull(),
                        "diff --git a/a b/a\n+x\n",
                        1000,
                    )
        message = str(context.exception)
        self.assertIn("no choices", message)
        self.assertIn("choices", message)
        self.assertIn("[REDACTED]", message)
        self.assertNotIn("sk-secret", message)
        self.assertEqual(
            ai_review.safe_failure_status(context.exception),
            "OpenRouter request failed",
        )

    def test_empty_content_reports_finish_reason_and_reasoning_diagnostics(self):
        fake_response = self.FakeResponse(
            {
                "choices": [
                    {
                        "finish_reason": "stop",
                        "message": {
                            "content": "",
                            "reasoning": "thinking...",
                        },
                    }
                ],
                "usage": {"completion_tokens_details": {"reasoning_tokens": 4321}},
            }
        )
        with mock.patch.dict(os.environ, self.env(), clear=True):
            with mock.patch.object(
                ai_review.urllib.request, "urlopen", return_value=fake_response
            ):
                with self.assertRaises(ai_review.OpenRouterRequestError) as context:
                    ai_review.review_with_openrouter(
                        "sk-secret",
                        "test/model",
                        make_pull(),
                        "diff --git a/a b/a\n+x\n",
                        1000,
                    )
        message = str(context.exception)
        self.assertIn("empty review", message)
        self.assertIn("finish_reason='stop'", message)
        self.assertIn("max_tokens=1000", message)
        self.assertIn("reasoning_tokens=4321", message)
        self.assertIn("reasoning-only response", message)
        self.assertNotIn("sk-secret", message)


    def test_http_error_body_redacts_api_key(self):
        url = ai_review.OPENROUTER_API
        error = urllib.error.HTTPError(
            url,
            500,
            "server error",
            {},
            io.BytesIO(b'{"error": "echoed sk-secret"}'),
        )
        with mock.patch.dict(os.environ, self.env(), clear=True):
            with mock.patch.object(
                ai_review.urllib.request, "urlopen", side_effect=error
            ):
                with self.assertRaises(ai_review.OpenRouterRequestError) as context:
                    ai_review.review_with_openrouter(
                        "sk-secret",
                        "test/model",
                        make_pull(),
                        "diff --git a/a b/a\n+x\n",
                        1000,
                    )
        message = str(context.exception)
        self.assertNotIn("sk-secret", message)
        self.assertIn("[REDACTED]", message)

    def env(self) -> dict:
        return {
            "GITHUB_SERVER_URL": "https://github.com",
            "GITHUB_REPOSITORY": "owner/repo",
        }


if __name__ == "__main__":
    unittest.main()
