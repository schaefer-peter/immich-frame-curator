#!/usr/bin/env python3
"""Standard-library unit tests for ai_review.py (no network access)."""

from __future__ import annotations

import contextlib
import io
import json
import os
import sys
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

    def test_empty_diff_returns_empty_string(self):
        self.assertEqual(ai_review.filter_diff(""), "")
        self.assertEqual(ai_review.filter_diff("  \n"), "")

    def test_preserves_section_bytes_exactly(self):
        diff = make_diff(["a.txt", "b.txt"])
        filtered = ai_review.filter_diff(diff)
        self.assertEqual(filtered, diff)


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

        # Capture summaries even though main raises after publishing.
        summaries: list[str] = []
        review_mock = mock.Mock(
            side_effect=["review 1", RuntimeError(f"upstream boom {sentinel}"), "review 3"]
        )
        with mock.patch.dict(
            os.environ,
            self.base_env(MAX_DIFF_CHARS=str(max_chars)),
            clear=True,
        ):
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
                            with contextlib.redirect_stdout(io.StringIO()):
                                with contextlib.redirect_stderr(
                                    stderr := io.StringIO()
                                ):
                                    with self.assertRaises(RuntimeError):
                                        ai_review.main()

        self.assertEqual(review_mock.call_count, 3)
        body = github.posted_body
        self.assertIsNotNone(body)
        self.assertNotIn(sentinel, body)
        self.assertIn("unexpected review error", body)
        self.assertIn(sentinel, stderr.getvalue())
        self.assertTrue(any(sentinel in summary for summary in summaries))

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

    def test_review_deadline_env_default_is_under_job_timeout(self):
        self.assertEqual(ai_review.DEFAULT_REVIEW_DEADLINE_SECONDS, 3300)
        github = FakeGitHub(make_pull(), make_diff(["docs/a.md"]))
        with self.assertRaises(RuntimeError):
            self.run_main(
                self.base_env(REVIEW_DEADLINE_SECONDS="not-a-number"),
                github,
                ["review"],
            )

    def test_comment_publish_failure_fails_clearly(self):
        class PublishFailingGitHub(FakeGitHub):
            def github_json(self, method: str, url: str, token: str, body=None):
                if method == "POST" and url.endswith("/comments"):
                    raise RuntimeError("publish boom")
                return super().github_json(method, url, token, body)

        github = PublishFailingGitHub(make_pull(), make_diff(["docs/a.md"]))

        with self.assertRaises(RuntimeError) as context:
            self.run_main(self.base_env(), github, ["review"])

        self.assertIn("publish boom", str(context.exception))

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


class BuildCommentTruncationTests(unittest.TestCase):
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
        workflow = (
            Path(ai_review.__file__).resolve().parents[1]
            / "workflows"
            / "ai-review.yml"
        )
        self.workflow = workflow.read_text(encoding="utf-8")

    def test_comment_command_condition_matches_script_contract(self):
        self.assertIn("github.event.comment.body == '/ai-review'", self.workflow)
        self.assertIn(
            "startsWith(github.event.comment.body, '/ai-review ')", self.workflow
        )
        self.assertNotIn("PR_HEAD_SHA", self.workflow)

    def test_review_deadline_is_passed_to_the_script(self):
        self.assertIn("REVIEW_DEADLINE_SECONDS:", self.workflow)
        self.assertIn("'3300'", self.workflow)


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

    def env(self) -> dict:
        return {
            "GITHUB_SERVER_URL": "https://github.com",
            "GITHUB_REPOSITORY": "owner/repo",
        }


if __name__ == "__main__":
    unittest.main()
