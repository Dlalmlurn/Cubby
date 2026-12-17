"""TC-CI-01、TC-CI-02，回归 Bug #3。运行 python3 -m unittest discover -s .github/scripts。"""
import base64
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
        self.lines = [f"value = {i}" for i in range(1, 81)]
        self.finding = dict(title="测试", severity="一般", module="公共", file="file", line=40,
                            quote=self.lines[39], steps="步骤", expected="预期", actual="实际")
        api = patch.object(review, "github", side_effect=self.github)
        api.start()
        self.addCleanup(api.stop)

    def github(self, path, data=None, accept=None):
        if path == "pulls/2":
            return self.pr
        if path.startswith("pulls/2/files?"):
            return [{"filename": "file", "sha": "abc",
                     "patch": "@@ -38,3 +38,3 @@\n value = 38\n value = 39\n-old\n+value = 40"}]
        if path == "git/blobs/abc":
            return {"content": base64.b64encode("\n".join(self.lines).encode()).decode()}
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
        finding = self.finding
        finding["severity"] = "轻微"
        with patch.object(review, "review", return_value={"summary": "检查", "findings": [finding]}) as model, \
                patch.object(review, "model", return_value={"verdict": "成立", "reason": "条件成立"}):
            self.assertEqual(review.main(), 1)
            self.assertEqual(len(self.bugs), 1)
            self.assertIn("优先级/低", self.bugs[0]["labels"])
            self.bugs.clear()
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

    def test_TC_CI_04_isolated_verification(self):
        findings = [dict(self.finding, title=name) for name in ("第一项", "第二项", "第三项")]
        responses = [{"summary": "检查", "findings": findings},
                     {"verdict": "不成立", "reason": "分支读反"},
                     {"verdict": "不确定", "reason": "缺乏证据"},
                     {"verdict": "成立", "reason": "可以复现"}]
        replies = [{"choices": [{"message": {"content": json.dumps(value)}}]} for value in responses]
        with patch.object(review, "request", side_effect=replies) as send:
            self.assertEqual(review.main(), 1)
        requests = [call.args[2] for call in send.call_args_list]
        self.assertEqual(len(requests), 4)
        payloads = [json.loads(req["messages"][1]["content"]) for req in requests]
        self.assertEqual(list(payloads[0]), ["diff"])
        self.assertIn("+40:value = 40", payloads[0]["diff"])
        for finding, payload in zip(findings, payloads[1:]):
            self.assertEqual(set(payload), {"finding", "code", "first_line"})
            self.assertEqual(payload["finding"]["title"], finding["title"])
            self.assertEqual(payload["first_line"], 10)
            self.assertEqual(payload["code"].splitlines(), self.lines[9:70])
        self.assertEqual([bug["title"] for bug in self.bugs], ["[BUG] 第三项"])
        self.assertIn("可以复现", self.bugs[0]["body"])
        doubts = self.comments[-1].split("### 未开单的疑点")[1]
        self.assertIn("分支读反", doubts)
        self.assertIn("缺乏证据", doubts)
        self.assertNotIn("第三项", doubts)

    def test_TC_CI_04_bad_evidence(self):
        findings = [dict(self.finding, **change) for change in
                    ({"quote": "伪造"}, {"file": "other"}, {"line": 39}, {"quote": " "}, {})]
        del findings[-1]["quote"]
        with patch.object(review, "model", return_value={"summary": "检查", "findings": findings}) as send:
            self.assertEqual(review.main(), 0)
            self.assertEqual(send.call_count, 1)
        self.assertFalse(self.bugs)
        self.assertEqual(self.comments[-1].count("- "), len(findings))

    def test_TC_CI_04_unavailable_or_invalid_verdict(self):
        failures = [TimeoutError(), {}, {"verdict": "成立", "reason": " "}, {"verdict": True, "reason": "?"}]
        result = {"summary": "检查", "findings": [self.finding] * len(failures)}
        with patch.object(review, "model", side_effect=[result, *failures]):
            self.assertEqual(review.main(), 0)
        self.assertFalse(self.bugs)
        self.assertIn("### 未开单的疑点", self.comments[-1])
        self.assertEqual(self.comments[-1].count("- "), len(failures))

    def test_TC_CI_04_partial_patch(self):
        change = {"filename": "file", "sha": "abc", "patch": "@@ -0,0 +1,2 @@\n+first\n+second"}
        with patch.object(review, "DIFF_LIMIT", len("diff file\n@@ -0,0 +1,2 @@\n+1:first\n")):
            diff, added, partial = review.numbered_diff([change])
        self.assertTrue(partial)
        self.assertNotIn("second", diff)
        self.assertEqual(added, {("file", 1): "abc"})
