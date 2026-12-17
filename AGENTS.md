# Cubby 协作约定

1. 开工前从 [模块索引](docs/README.md) 读本模块的功能分析和详细设计。先处理指派给自己的本模块高优先级 Bug，再做新功能。
2. 只改任务卡列出的本模块目录。接口契约、迁移和公共代码只由架构负责人修改。
3. 每个 PR 必须关联 Issue。功能分支用 feat/<模块>-xxx，正文写 Closes #编号 或 Refs #编号，关联任务卡。
4. 发现主干已有缺陷，先用 gh issue create 按 [Bug 表单](.github/ISSUE_TEMPLATE/bug.yml) 的字段开单，再建 fix/<issue号>-xxx 分支提修复 PR，正文写 Fixes #编号。
5. 修复须补一条回归测试，标注用例编号和 Bug 编号。PR 内作者自己编写、调通的失败测试不记 Bug。
6. 评审开出的单经核实不成立时，附证据、打「误报」标签后关闭。
7. 提交信息不加 AI 署名。
8. 在每个控制器方法上声明 `@AllowedRoles(USER)` 或 `@AllowedRoles(value = {USER, OPERATOR}, deniedCode = SEND_FORBIDDEN, deniedMessage = "当前账户无权办理寄件业务！")`，角色取自 `AllowedRoles.Role`，仅健康检查和认证入口使用 `@PermitAll`，未声明权限的业务方法默认拒绝。
