#!/usr/bin/env python3
"""Standard-library unit tests for ai_review.py (no network access)."""

from __future__ import annotations

import contextlib
import io
import json
import os
import sys
import unittest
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
    def __init__(self, pull: dict, diff: str, comments: list | None = None):
        self.pull = pull
        self.diff = diff
        self.comments = comments or []
        self.posted_body: str | None = None
        self.patched_body: str | None = None

    def github_json(self, method: str, url: str, token: str, body=None):
        if method == "GET" and "/pulls/" in url:
            return self.pull
        if method == "GET" and "/comments?per_page=" in url:
            return self.comments
        if method == "POST" and url.endswith("/comments"):
            self.posted_body = body["body"]
            return {"id": 101}
        if method == "PATCH" and "/issues/comments/" in url:
            self.patched_body = body["body"]
            return {}
        raise AssertionError(f"Unexpected GitHub call: {method} {url}")

    def github_request(self, method: str, url: str, token: str, body=None, accept: str = ""):
        if method == "GET" and accept.endswith(".diff"):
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

    def run_main(self, env: dict, github: FakeGitHub, review_side_effect):
        summaries: list[str] = []
        review_mock = mock.Mock(side_effect=review_side_effect)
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
                            with contextlib.redirect_stdout(io.StringIO()):
                                result = ai_review.main()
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
        section = make_section("src/Big.java", "\n".join(f"+line {i}" for i in range(60)))
        limit = 180
        chunks = ai_review.chunk_diff(section, limit)

        self.assertGreater(len(chunks), 1)
        self.assertEqual("".join(chunks), section)
        for chunk in chunks:
            self.assertLessEqual(len(chunk), limit)
            self.assertTrue(chunk.endswith("\n"))
        # Every chunk after the first starts on a complete line boundary.
        for chunk in chunks[1:]:
            self.assertTrue(chunk.startswith("+line ") or chunk.startswith("@@ "))

    def test_oversized_single_line_is_hard_split_without_loss(self):
        section = "diff --git a/x b/x\n" + "+" + "a" * 500 + "\n"
        chunks = ai_review.split_section(section, 60)
        self.assertEqual("".join(chunks), section)
        for chunk in chunks:
            self.assertLessEqual(len(chunk), 60)
            self.assertTrue(chunk)

    def test_invalid_limits_are_rejected(self):
        with self.assertRaises(ValueError):
            ai_review.chunk_diff("diff --git a/x b/x\n", 0)
        with self.assertRaises(ValueError):
            ai_review.split_section("abc", -1)

    def test_files_in_chunk_lists_file_paths(self):
        chunk = make_diff(["a.txt", "dir/b.java"])
        self.assertEqual(ai_review.files_in_chunk(chunk), ["a.txt", "dir/b.java"])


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

    def test_explicit_head_sha_overrides_pull_api_sha(self):
        pull = make_pull(sha="1111111111111111111111111111111111111111")
        diff = make_diff(["docs/a.md"])
        github = FakeGitHub(pull, diff)

        self.run_main(
            self.base_env(PR_HEAD_SHA="2222222222222222222222222222222222222222"),
            github,
            ["## Summary\nok"],
        )

        self.assertIn("`222222222222`", github.posted_body)
        self.assertNotIn("`111111111111`", github.posted_body)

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

    def test_any_chunk_failure_fails_clearly_without_posting(self):
        paths = [f"src/File{i}.java" for i in range(3)]
        diff = make_diff(paths)
        sections = ai_review.split_diff_sections(diff)
        max_chars = max(len(section) for section in sections)
        github = FakeGitHub(make_pull(), diff)

        with self.assertRaises(RuntimeError) as context:
            self.run_main(
                self.base_env(MAX_DIFF_CHARS=str(max_chars)),
                github,
                ["review 1", RuntimeError("upstream boom"), "review 3"],
            )

        self.assertIn("Review failed for chunk 2/3", str(context.exception))
        self.assertIn("upstream boom", str(context.exception))
        self.assertIsNone(github.posted_body)
        self.assertIsNone(github.patched_body)

    def test_blank_head_sha_env_falls_back_to_api(self):
        self.assertEqual(
            ai_review.resolve_head_sha("   ", make_pull(sha="feedface1234")),
            "feedface1234",
        )
        self.assertEqual(ai_review.resolve_head_sha(None, make_pull(sha="feedface1234")), "feedface1234")
        self.assertEqual(ai_review.resolve_head_sha("cafebabe", make_pull()), "cafebabe")
        self.assertEqual(ai_review.resolve_head_sha("", {"head": {}}), "")

    def test_invalid_pr_number_and_chunk_cap_are_rejected(self):
        github = FakeGitHub(make_pull(), make_diff(["a.txt"]))
        with self.assertRaises(RuntimeError):
            self.run_main(self.base_env(PR_NUMBER="12/../bad"), github, ["x"])
        with self.assertRaises(RuntimeError):
            self.run_main(self.base_env(MAX_REVIEW_CHUNKS="0"), github, ["x"])
        with self.assertRaises(RuntimeError):
            self.run_main(self.base_env(MAX_DIFF_CHARS="nope"), github, ["x"])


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

    def env(self) -> dict:
        return {
            "GITHUB_SERVER_URL": "https://github.com",
            "GITHUB_REPOSITORY": "owner/repo",
        }


if __name__ == "__main__":
    unittest.main()
