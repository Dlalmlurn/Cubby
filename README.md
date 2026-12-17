# Cubby 校园快递收发系统

Cubby 是面向校园驿站的五人课程设计项目。学生、自助出库机和工作人员共用一套 Java 服务及 PostgreSQL 数据库。当前版本提供可浏览的页面、接口草案、数据库迁移和测试工具。服务端已接入工作人员上岗、学生注册与登录、设备认证和会话复核。到件登记、上架、台账与学生端待取首页已接入真实服务。

| 使用端 | 入口 | 可浏览内容 |
| --- | --- | --- |
| 学生 Android 应用 | `android/app-student` | 从登录进入，点“全部页面”切换待取、身份码、寄件、个人中心、通知等 13 个页面 |
| 自助出库机 | `android/app-kiosk` | 平板横屏，依次扫取件码、拍照、扫身份码并提交，最后查看结果 |
| 工作人员 Web | `web-staff` | 侧栏切换登录及 8 个业务页面，另有取件标签和快递面单模板 |

## 阅读与协作

1. 先看[业务流程](docs/1-需求分析/1-业务流程分析.md)和[变更记录](docs/变更记录.md)，从[模块索引](docs/README.md#模块索引)进入对应的功能分析与详细设计。
2. 对照[总体结构](docs/2-系统设计/1-总体结构设计.md)、[数据库设计](docs/2-系统设计/2-数据库设计.md)和[接口契约](api/openapi.yaml)，按[协作约定](AGENTS.md)领取[任务卡](.github/ISSUE_TEMPLATE/task.yml)。
3. 从[规则与用例对照](docs/3-系统测试.md#规则与用例对照)查找验收条件，按[测试说明](testing/README.md)执行两轮测试，导出用例和 BUG 清单。

仓库负责人可用 [标签脚本](scripts/setup-labels.sh) 初始化 [Issue 标签](.github/labels.md)。[CI](.github/workflows/ci.yml) 按改动目录选择构建端，[PR 检查](.github/workflows/pr-check.yml)核对关联编号，[主干故障工作流](.github/workflows/ci-failure-issue.yml)记录失败运行。

[代码评审](.github/workflows/review.yml)仅处理仓库内分支，普通 PR 开启或草稿转为待评审时执行，在 PR 评论中单独写 /review 可重审。配置仓库密钥 DEEPSEEK_API_KEY 后，[评审脚本](.github/scripts/review.py)首轮只发送有长度限制的差异，要求标注新增行的位置和原文。逐条复核时只发送该条描述及引用行上下各 30 行代码。仓库变量 DEEPSEEK_BASE_URL 和 DEEPSEEK_MODEL 默认为 https://api.deepseek.com 和 deepseek-v4-flash。

未配置密钥或首轮模型服务不可用时记录并放行。首轮输出无法解析时留言并标记失败，发送 `/review` 可重试。缺少有效引用、复核不成立或无法确认的疑点只列入总结。复核成立的轻微问题列入总结，一般及以上缺陷开单并阻止通过。作者在 PR 正文逐条写 `Fixes #编号` 后推送修复，误报附证据、打「误报」标签后关闭。推送只复核该 PR 未处理的评审单，不重新调用模型。分支保护使用 PR head 上的 `review` 提交状态。可在已合并的 PR 评论 `/review` 补评。

## 本地启动

### 先看工作人员端

安装 Node.js 22.22.2、JDK 21 和 Maven。页面可独立运行，开发服务器将 `/api` 转发到本机 8080 端口。

```sh
cd web-staff
npm install
npm run dev
```

打开 <http://localhost:5173>。生产构建和单元测试使用 `npm run build && npm test`。浏览器测试首次运行前执行 `npx playwright install chromium --only-shell`，然后执行 `npm run test:e2e`。

### 使用 Docker Compose

在仓库根目录执行以下命令，启动 PostgreSQL 16、MinIO、服务端及 Nginx。Web 地址为 <http://localhost:8081>，MinIO API 和控制台分别监听 9000、9001。默认账户和密码仅供本机开发，端口绑定在回环地址。

```sh
read -rs -p "OP01 初始口令 " CUBBY_DEV_OPER_PASSWORD
export CUBBY_DEV_OPER_PASSWORD
docker compose -f deploy/docker-compose.yml up -d --build
curl http://localhost:8080/api/health
# 在空白演示库增加示例库位。正式库位由 G 模块维护。
docker compose -f deploy/docker-compose.yml exec -T postgres psql -U cubby -d cubby \
  -c "INSERT INTO shelf_location(shelf_no,layer_no) VALUES ('01',1),('01',2) ON CONFLICT DO NOTHING"
docker compose -f deploy/docker-compose.yml down
```

服务启动后健康检查返回 `status` 为 `UP` 和当前时间。最后一行用于停止服务，保留数据卷。MinIO 预留。入库 JPEG、PNG 原图存放在服务端文件系统，Compose 挂载 inbound-photos 卷，独立启动默认使用 `~/.cubby/inbound`，可用 CUBBY_PHOTO_DIRECTORY 更改。单张限制 10 MB、2500 万像素。照片按包裹编号及引用授权读取，备份时应同时保留数据库和照片卷。

### 到件联调

用 OP01 和首次初始化的口令上岗，选中已配置的库位。登记时只保留编号，确认实物位置后在“确认上架”扫取件码或从待上架台账逐件办理。学生用相同号码注册或登录后，刷新待取首页。标签用 CODE128，演示请使用数字或英文字母货架号。

浏览器到件测试连接本机 8080 的独立测试服务，需有 OP01、01 号架第 2 层，并为 Playwright 导出相同的 CUBBY_DEV_OPER_PASSWORD。测试会写入新运单和照片。未设置口令时本机仅执行导航测试。CI 的 web 作业自动启用临时数据库和服务。扫码枪、相机和纸质打印留给系统测试。

### 独立运行服务端

需要 JDK 21、Maven 和 PostgreSQL 16。可先从根目录运行 `docker compose -f deploy/docker-compose.yml up -d postgres`，或准备本地空库。默认连接 `jdbc:postgresql://localhost:5432/cubby`，开发账户为 `cubby`，密码为 `cubby-dev`。使用 `DB_URL`、`DB_USER`、`DB_PASSWORD` 覆盖。

```sh
cd server
mvn -q verify
java -jar target/cubby.jar --spring.profiles.active=dev
```

Spring Boot 3 启动时由 Flyway 按 V1 至 V7 创建 [16 张表](docs/2-系统设计/2-数据库设计.md)，预置首位工作人员 OP01 的档案。迁移集成测试单独使用 Testcontainers，无 Docker 时自动跳过。验收测试在 CI 强制使用 Testcontainers，本机缺少 Docker 默认跳过。仅在专用临时数据库上可用 `mvn -Dcubby.test.port=端口 verify`，该命令会清空本机 cubby_test 库的测试数据。Spring Security 为健康检查和认证入口放行，其他请求校验 Bearer JWT。可通过 `JWT_SECRET_BASE64` 配置至少 32 字节随机密钥的 Base64 编码，未配置时每次启动生成临时密钥。应用时间通过 `Clock` 注入，业务时区为上海。

[开发配置](server/src/main/resources/application-dev.yaml)在 dev 环境读取 CUBBY_DEV_OPER_PASSWORD 和 CUBBY_DEV_DEVICE_SECRET。OP01 档案不含登录口令，凭据初始化与业务会话核验见[认证设计](docs/2-系统设计/1-总体结构设计.md#认证与会话)。独立启动前导出上述环境变量。开发环境模拟短信验证码见服务端控制台，首次使用请先注册。

### Android 两个应用

使用 Maven、JDK 21、Android SDK Platform 37.2、Build Tools 36.0.0 和仓库内 Gradle Wrapper。首次使用时按实际 SDK 位置创建本机配置。

```sh
cd android
printf 'sdk.dir=%s\n' "$HOME/Android/Sdk" > local.properties
./gradlew assembleDebug testDebugUnitTest
```

学生端调试默认使用 `http://10.0.2.2:8081/api/`，可通过 Gradle 属性 `-PcubbyApiUrl=https://主机/api/` 切换。生产包使用 HTTPS。

在 Android Studio 打开 `android/`，选择 `app-student` 或 `app-kiosk` 运行。调试 APK 位于各应用的 `build/outputs/apk/debug/`。两个应用使用 Kotlin、Compose、Material 3 和 Hilt，最低 API 26。学生端目标 API 37，专用出库机为保留平板横屏请求使用目标 API 35。公共模块提供网络客户端、主题、导航和扫码接口。

## 契约生成

三端构建从 `api/openapi.yaml` 自动生成代码。服务端输出至 `server/target/generated-sources/openapi`，Web 输出至 `web-staff/src/generated`，Android 输出至 `android/core-network/build/generated/openapi`。单独生成可在 server 运行 `mvn generate-sources openapi-generator:generate@web openapi-generator:generate@android`。使用方式见[代码约定](docs/2-系统设计/1-总体结构设计.md#代码约定)。

## 目录导览

| 目录 | 内容 |
| --- | --- |
| [api](api/openapi.yaml) | A–J 模块的 OpenAPI 3 契约草案 |
| [server](server/) | Java 服务，按业务模块分包，`common/external` 中短信、支付、取号、物流查询均为 Mock |
| [android](android/) | 两个应用和 `core-network`、`core-ui`、`core-scan` |
| [web-staff](web-staff/) | Vue 3、TypeScript、Vite、Element Plus、Vue Router 和 Pinia |
| [testing](testing/README.md) | YAML 用例、两轮测试、缺陷管理及 Excel 导出 |
| [docs](docs/README.md) | 需求分析、系统设计、系统测试与业务变更记录 |
| [deploy](deploy/docker-compose.yml) | 本地四服务编排 |
| [.github](.github/) | Issue 与 PR 模板、标签清单、持续集成 |
