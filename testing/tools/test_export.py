"""运行 python3 -m unittest discover -s testing/tools。"""
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from openpyxl import load_workbook

import export


class ExportTest(unittest.TestCase):
    def test_TC_CI_05_false_positives_by_source(self):
        issues = json.loads((export.ROOT / "examples/issues.json").read_text(encoding="utf-8"))
        issues.extend([
            dict(issues[1], number=4, labels=["误报", "Bug"], body=""),
            dict(issues[1], number=5, pull_request={}),
            dict(issues[2], number=6, labels=["误报", "来源:系统测试", "Bug"]),
        ])
        with TemporaryDirectory() as out:
            export.export_bugs(Path(out), issues)
            book = load_workbook(Path(out) / "BUG清单.xlsx")
            self.assertEqual([cell.value for cell in book["BUG清单"]["A"]], ["Bug编号", 1001])
            summary = {(field, name): (count, errors)
                       for field, name, count, errors in book["汇总"].values}
            for name in ["CI", "代码评审", "未标注"]:
                self.assertEqual(summary["来源", name], (0, 1))
            self.assertEqual(summary["来源", "系统测试"], (1, 1))
            self.assertEqual(summary["严重程度", "严重"], (1, None))
            self.assertEqual(summary["轮次", "第1轮"], (1, None))
            self.assertEqual(summary["总计", "所有来源"], (1, 4))
