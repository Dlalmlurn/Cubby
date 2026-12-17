"""TC-CI-01、TC-CI-02，回归 Bug #3。运行 python3 -m unittest discover -s .github/scripts。"""
import json
import os
import unittest
from unittest.mock import patch

import review


class ReviewTest(unittest.TestCase):
    def setUp(self):
        self.pr = {"number": 2, "body": "", "html_url": "https://github.com/test/repo/pull/2",
                   "head": {"sha": "123", "ref": "feat/J-test", "repo": {"full_name": "test/repo"}}}
        self.env = patch.dict(os.environ, PR_NUMBER="2", GITHUB_REPOSITORY="test/repo",
                              DEEPSEEK_API_KEY="fake", REVIEW_ACTION="opened", REVIEW_HEAD="123")
        self.env.start()
        self.addCleanup(self.env.stop)
        self.bugs, self.comments = [], []
        api = patch.object(review, "github", side_effect=self.github)
        api.start()
        self.addCleanup(api.stop)

    def github(self, path, data=None, accept=None):
        if path == "pulls/2":
            return "diff" if accept else self.pr
        if path.startswith("pulls/2/files?"):
            return [{"filename": "file"}]
        if path.startswith("issues?state=open&labels=bug"):
            return self.bugs
        if path == "issues":
            self.bugs.append(dict(data, number=len(self.bugs) + 8))
            return self.bugs[-1]
        if path == "issues/2/comments":
            self.comments.append(data["body"])
            return
        self.fail(path)

    def test_TC_CI_01_fences(self):
        value = {"summary": "通过", "findings": []}
        for wrapper in [" {} ", "\n```JSON\n{}\n``` ", "```\n{}\n```"]:
            content = wrapper.format(json.dumps(value))
            reply = {"choices": [{"message": {"content": content}}]}
            with patch.object(review, "request", return_value=reply) as send:
                self.assertEqual(review.main(), 0)
                self.assertEqual(send.call_args.args[2]["response_format"], {"type": "json_object"})

    def test_TC_CI_01_invalid(self):
        for content in ["", None, "模型原文", "{}", "[]"]:
            with patch.object(review, "request", return_value={"choices": [{"message": {"content": content}}]}):
                self.assertEqual(review.main(), 1)
                self.assertIn("评审输出无法解析", self.comments[-1])
                self.assertNotIn("模型原文", self.comments[-1])

    def test_TC_CI_02_unavailable(self):
        with patch.object(review, "review", side_effect=TimeoutError):
            self.assertEqual(review.main(), 0)
        with patch.dict(os.environ, DEEPSEEK_API_KEY=""), patch.object(review, "review") as model:
            self.assertEqual(review.main(), 0)
            model.assert_not_called()

    def test_TC_CI_02_gate(self):
        finding = dict(title="测试", severity="轻微", module="J", file="file", line=1,
                       steps="步骤", expected="预期", actual="实际")
        with patch.object(review, "review", return_value={"summary": "检查", "findings": [finding]}) as model:
            self.assertEqual(review.main(), 0)
            self.assertFalse(self.bugs)
            finding["severity"] = "一般"
            self.assertEqual(review.main(), 1)
            self.assertEqual(review.main(), 1)
            self.assertEqual(len(self.bugs), 1)
            self.bugs.append(dict(number=9, body=self.bugs[0]["body"].replace("pull/2", "pull/22")))
            model.reset_mock()
            os.environ["REVIEW_ACTION"] = "synchronize"
            for body in ["Refs #8", "<!-- Fixes #8 -->", "Fixes #80"]:
                self.pr["body"] = body
                self.assertEqual(review.main(), 1)
            self.pr["body"] = "Closes #2\nFixes #8"
            self.assertEqual(review.main(), 0)
            self.pr["body"] = ""
            self.bugs.pop(0)
            self.assertEqual(review.main(), 0)
            model.assert_not_called()

    def test_TC_CI_03_comment_permissions(self):
        """Bug #5，发布到 PR 需要写入权限，脚本必须来自受信任基线。"""
        workflow = (review.ROOT / ".github/workflows/review.yml").read_text()
        for scope in ("pull-requests", "issues", "statuses"):
            self.assertRegex(workflow, rf"(?m)^  {scope}: write$")
        self.assertIn("github.event.pull_request.base.sha || github.sha", workflow)
        self.assertIn("persist-credentials: false", workflow)
