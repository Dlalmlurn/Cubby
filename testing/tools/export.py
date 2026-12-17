"""导出两轮执行结果及正式缺陷。默认只读取本地文件。"""
import argparse
import json
import re
import subprocess
from collections import Counter
from pathlib import Path
from xml.etree import ElementTree

import yaml
from openpyxl import Workbook
from openpyxl.styles import Alignment, Font, PatternFill
from openpyxl.utils import get_column_letter

ROOT = Path(__file__).resolve().parents[1]
CASE_ID = re.compile(r"TC-[A-J][0-9]{2}-[0-9]{2}(?![0-9])")
BUG_COLUMNS = "Bug编号 Bug标题 所属模块 严重程度 优先级 Bug类型 重现步骤 Bug状态 提交者 是否确认 解决者 解决方案 解决日期 关闭者 关闭日期 附件（截图...） 来源 轮次".split()
DIMENSIONS = {
    "来源": ["CI", "代码评审", "系统测试"],
    "轮次": ["第1轮", "第2轮"],
    "严重程度": ["致命", "严重", "一般", "轻微"],
}


def playwright_specs(suite):
    yield from suite.get("specs", [])
    for child in suite.get("suites", []):
        yield from playwright_specs(child)


def report_results(path):
    if path.suffix == ".xml":
        for test in ElementTree.parse(path).iter("testcase"):
            failed = test.find("failure") is not None or test.find("error") is not None
            skipped = test.find("skipped") is not None
            yield test.get("name", ""), "失败" if failed else "跳过" if skipped else "通过"
    else:
        for spec in playwright_specs(json.loads(path.read_text(encoding="utf-8"))):
            for test in spec["tests"]:
                runs = test["results"]
                status = runs[-1]["status"] if runs else "skipped"
                yield spec["title"], {"passed": "通过", "skipped": "跳过"}.get(status, "失败")


def round_results(paths):
    results = {}
    for path in paths:
        for name, result in report_results(path):
            for code in CASE_ID.findall(name):
                # 同轮多个终端运行同一用例时，保留最差结果。
                results[code] = max(results.get(code, "通过"), result, key=["通过", "跳过", "失败"].index)
    return results


def add_row(sheet, values, header=False):
    sheet.append(values)
    row = sheet.max_row
    sheet.row_dimensions[row].height = 38 if header else 64
    for cell in sheet[row]:
        if isinstance(cell.value, str):
            cell.data_type = "s"  # Issue 正文按文本写入，防止公式执行。
        cell.alignment = Alignment(vertical="center", wrap_text=True)
        if header:
            cell.font = Font(bold=True, color="FFFFFF")
            cell.fill = PatternFill("solid", fgColor="155E52")
    return row


def set_widths(sheet, widths):
    for index, width in enumerate(widths, 1):
        sheet.column_dimensions[get_column_letter(index)].width = width


def export_cases(out, rounds):
    book = Workbook()
    sheet = book.active
    sheet.title = "功能测试用例设计"
    set_widths(sheet, [19, 39, 32, 42, 29])
    seen = set()
    for path in sorted((ROOT / "cases").glob("*.yaml")):
        for case in yaml.safe_load(path.read_text(encoding="utf-8")):
            code = case["编号"]
            if not CASE_ID.fullmatch(code) or code in seen:
                raise ValueError(f"用例编号无效或重复 {code}")
            seen.add(code)
            row = add_row(sheet, ["用例编号", code, None, "模块名称", case["模块"]], True)
            sheet.merge_cells(f"B{row}:C{row}")
            for key in ("功能描述", "测试目的", "测试准备", "预置条件"):
                label = "模块主要\n功能描述" if key == "功能描述" else key
                row = add_row(sheet, [label, case[key]])
                sheet.merge_cells(f"B{row}:E{row}")
            add_row(sheet, ["序号", "操作步骤描述", "输入数据", "预期结果", "测试执行结果"], True)
            results = "\n".join(f"第{i}轮 {r.get(code, '未执行')}" for i, r in enumerate(rounds, 1))
            for step in case["步骤"]:
                add_row(sheet, [step[k] for k in ("序号", "操作", "输入", "预期")] + [results])
            if len(case["步骤"]) > 1:
                sheet.merge_cells(f"E{sheet.max_row - len(case['步骤']) + 1}:E{sheet.max_row}")
    book.save(out / "测试用例.xlsx")


def issues_from_github(repo):
    pages = subprocess.check_output([
        "gh", "api", "--paginate", "--slurp",
        f"repos/{repo}/issues?state=all&per_page=100",
    ], text=True)
    return [item for page in json.loads(pages) for item in page]


def bug_row(issue, false_positives):
    fields = dict(re.findall(r"^### ([^\n]+)\n(.*?)(?=^### |\Z)",
                             (issue.get("body") or "").replace("\r", ""), re.M | re.S))
    fields = {k.strip(): v.strip() for k, v in fields.items() if v.strip() != "_No response_"}
    labels = [label["name"] if isinstance(label, dict) else label for label in issue.get("labels", [])]
    if "pull_request" in issue or ("bug" not in {label.lower() for label in labels} and not (
            fields.get("关联用例") and fields.get("重现步骤"))):
        return None
    for field, separator in (("来源", ":"), ("轮次", "/"), ("所属模块", "/"),
                             ("严重程度", "/"), ("优先级", "/")):
        prefix = ("模块" if field == "所属模块" else field) + separator
        tag = next((label[len(prefix):] for label in labels if label.startswith(prefix)), None)
        if tag and not (field == "所属模块" and fields.get(field, "").startswith(tag + " ")):
            fields[field] = tag
        fields[field] = fields.get(field) or "未标注"
    if "误报" in labels:
        false_positives[fields["来源"]] += 1
        return None
    state = next((tag.split("/", 1)[1] for tag in labels if tag.startswith("状态/")), "已提交")
    if issue["state"] == "closed":
        state = "已关闭"
    details = "\n".join(fields.get(key, "") for key in ("关联用例", "重现步骤", "预期结果", "实际结果", "关联 PR", "代码位置"))
    return [
        1000 + issue["number"], issue["title"], fields["所属模块"], fields["严重程度"],
        fields["优先级"], fields.get("Bug类型", "未标注"), details, state, issue["user"]["login"],
        "否" if state == "已提交" else "是", fields.get("解决者"), fields.get("解决方案"),
        fields.get("解决日期"), (issue.get("closed_by") or {}).get("login"),
        (issue.get("closed_at") or "")[:10], fields.get("截图"), fields["来源"], fields["轮次"],
    ]


def export_bugs(out, issues):
    book = Workbook()
    sheet = book.active
    sheet.title = "BUG清单"
    sheet.freeze_panes = "C2"
    set_widths(sheet, [14, 36, 26, 13, 12, 16, 55, 15, 18, 13, 18, 32, 16, 18, 16, 38, 16, 14])
    add_row(sheet, BUG_COLUMNS, True)
    totals = {field: Counter() for field in DIMENSIONS}
    false_positives = Counter()
    for issue in issues:
        if row := bug_row(issue, false_positives):
            add_row(sheet, row)
            for field, counts in totals.items():
                counts[row[BUG_COLUMNS.index(field)]] += 1
    sheet.auto_filter.ref = sheet.dimensions
    summary = book.create_sheet("汇总")
    summary.freeze_panes = "A2"
    set_widths(summary, [18, 24, 14, 14])
    add_row(summary, ["统计维度", "分类", "缺陷数", "误报数"], True)
    for field, counts in totals.items():
        categories = set(counts)
        if field == "来源":
            categories.update(false_positives)
        for value in DIMENSIONS[field] + sorted(categories - set(DIMENSIONS[field])):
            errors = false_positives[value] if field == "来源" else None
            index = add_row(summary, [field, value, counts[value], errors])
            summary.row_dimensions[index].height = 24
    add_row(summary, ["总计", "所有来源", sheet.max_row - 1, sum(false_positives.values())], True)
    book.save(out / "BUG清单.xlsx")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=ROOT / "out")
    for i in [1, 2]:
        parser.add_argument(f"--round{i}", nargs="+", type=Path, default=[], metavar="REPORT")
    source = parser.add_mutually_exclusive_group()
    source.add_argument("--repo", metavar="OWNER/REPO")
    source.add_argument("--issues", type=Path)
    args = parser.parse_args()
    issues = []
    if args.repo:
        issues = issues_from_github(args.repo)
    elif args.issues:
        issues = json.loads(args.issues.read_text(encoding="utf-8"))
    args.out.mkdir(parents=True, exist_ok=True)
    export_cases(args.out, [round_results(args.round1), round_results(args.round2)])
    export_bugs(args.out, issues)


if __name__ == "__main__":
    main()
