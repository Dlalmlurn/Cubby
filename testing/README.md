# 系统测试与导出

[系统测试](../docs/3-系统测试.md)按 A 至 J 列出 157 条规则与 106 条用例的对应关系。每条用例在 [cases](cases/) 中保留编号、测试准备、步骤、预期结果和对应规则。

## 两轮执行

1. 首轮固定测试版本与环境。JUnit 的 testcase 名称或 Playwright 标题包含用例编号。手工结果可在导出的执行结果列补录。
2. PR 作者调通自己新增的测试不记 Bug。发现主干缺陷先用 gh issue create 按 [Bug 表单](../.github/ISSUE_TEMPLATE/bug.yml)建单，记录关联用例、复现数据、预期、实际与脱敏截图。按[标签清单](../.github/labels.md)标注来源、模块、严重程度、优先级和首次发现轮次。
3. 修复 PR 写 Fixes #编号，补回归测试，标注用例编号和 Bug 编号。合并后第二轮重跑失败用例及相关场景。回归通过后确认关闭，仍失败则重新打开原单。保留两轮原始报告，重新导出前备份手工补录内容。

## 本地示范

在 `testing/` 下使用 Python 3.11 或更高版本。

```sh
python3 -m venv .venv
.venv/bin/pip install -r requirements.txt
.venv/bin/python tools/export.py --round1 examples/round1.xml \
  --round2 examples/round2.json --issues examples/issues.json --out out/demo
```

`examples/` 使用虚构数据。结果为 `out/demo/测试用例.xlsx` 和 `out/demo/BUG清单.xlsx`。示范用例 TC-A01-01 第一轮失败、第二轮通过，示范 Issue 1 对应 Bug 1001。示范 Issue 2 和 3 分别计入代码评审、CI 的误报数，正表只有 Bug 1001。直接执行 `tools/export.py` 默认只读本地用例，在 `out/` 生成未执行用例及空清单。

## 导入真实报告

每轮可接多个 JUnit XML 和 Playwright JSON。保留两份不同文件，避免后一次运行覆盖前一次。Playwright 输出在 `web-staff/test-results/playwright.json`，Maven 报告在 `server/target/surefire-reports/`。当前骨架的构建冒烟测试不计入业务用例。

```sh
.venv/bin/python tools/export.py --round1 out/first/*.xml out/first/playwright.json \
  --round2 out/second/*.xml out/second/playwright.json --repo OWNER/REPO
```

- 结果按整条用例合并，缺失为未执行。同轮多报告取失败、跳过、通过中较差的一项。Playwright 单个测试取最后一次尝试。
- 仅指定 `--repo` 时执行已登录且支持 `--slurp` 的 `gh api`，分页读取全部状态的 Issue。也可用 `--issues` 传本地 JSON 数组。跳过 PR。导入带 Bug 标签的 Issue，兼容旧表单中同时填写关联用例和重现步骤的条目。
- BUG 清单按来源、轮次和严重程度筛选，带「误报」标签的单从正表和各维度缺陷数中剔除，汇总页按来源单列误报数。标签优先于表单，缺失的分类记为未标注。轮次按首次发现计算，跨轮回归不重复计数。
- Bug 编号等于 1000 加 Issue 号。状态从 `状态/` 标签和关闭状态提取，提交者使用 GitHub 登录名。缺失的解决者、解决方案、解决日期和关闭者留空，可在导出后补录。附件保留原链接文本。
- 工作簿只放在被忽略的 `out/` 或仓库外。示范报告和正式报告请分目录保存。
