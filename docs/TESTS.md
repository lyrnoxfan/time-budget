# 分阶段验收与改动目录

## 0 · 基线检查

原 `/home/user/workspace` 未发现该项目；通用 `repo` 目录属于另一个项目，原计算环境磁盘已满。保留旧仓库，未读取或更改无关源码、未推送远端。新建独立工程，使用 Linux、JDK 17、Android SDK 35、Node 24 和 pnpm 11；不复用其他 Worker、D1 或 Android 包名。

## 1 · 本机统计

文件：`android/core/.../Usage.kt`、`UsageTest.kt`、`android/app/.../UsageStore.kt`、`MainActivity.kt`、`app/schemas/*`。实现事件区间投影、小时/历史分页、Room 水位事务、应用检测和权限引导。五项 Kotlin 单测：跨日/周/月，分屏和同包合并，夏令时重复小时，游标重试，未知状态及重复事件。Android OEM 事件覆盖和权限状态的实际影响仍需设备测试。

## 2 · 本机限制

文件：`android/core/.../Policy.kt`、`PolicyTest.kt`、`android/app/.../Controls.kt`、`LimitService.kt`、`res/xml/limits.xml`、`AndroidManifest.xml`。多规则、设备与应用日/周/月规则、过午夜定时、白名单和暂时解除，已同步策略保存在本机。三项 Kotlin 单测：多规则及白名单、单包临时额度到期、跨夜星期。尚未验收前台叠层、权限关闭/恢复、重启和断网时的实际设备行为。

## 3 · Worker/D1 与 Android 同步

文件：`backend/migrations/0001_initial.sql`、`src/{index,schema,security,fcm}.ts`、`wrangler.toml`、`test/integration.test.mjs`、`android/app/.../Sync.kt`。注册、服务端会话、设备一次性绑定与撤销、日快照、策略版本、指令状态机、限制日志，FCM 仅唤醒，REST 是队列来源。Miniflare 测试运行真实 Worker 与本地 D1，不依赖替换掉数据库的 mock；测试客户端回执不等于手机执行。

## 4 · Web 控制台

文件：`web/src/pages/index.astro`、`src/components/{Dashboard.tsx,chart.ts,style.css}`、`public/_headers`、`scripts/headers.mjs`、`test/browser_smoke.py`。真实接口支持登录/注册、设备、用量图表与排行、规则、命令和日志。

## 5 / 6 · 联调与交付边界

本地测试范围与结果见证据文件。未部署到公网，未调用真实 FCM，未在 Android 真机或模拟器上实际跑权限、前台覆盖、通话白名单、断网或重启，也未验证 APK 在 Android 上安装后首次启动。测试流程和文档已提供；没有宣称分发审核、正式签名或生产加固完成。

下轮验收：在隔离 D1/Worker 与专用 Firebase 项目用两台已授权测试机配对、撤销、超时阻止、核对用量及多窗口；关闭权限、切网、重启、测试离线规则及恢复；手机已收到指令但回执网络中断时，用同一指令 ID 重试；最后核查用户与设备隔离、系统功能和紧急拨号入口。不应用真实紧急号码发起测试呼叫。

## 2026-11-25 · 实测结果

- Android：纯 Kotlin 测试 8/8；已构建并校验 Debug APK 的 v2 签名。包名 `dev.screentime`，版本 `0.1.0`，最低 Android 10，目标 API 35。签名校验不等同于安装或真机验收。
- Worker/D1：TypeScript 检查、8/8 集成测试、本地迁移（16 条 SQL）及 Wrangler 部署 dry-run 通过。覆盖账号与设备隔离、一次性码、策略 CAS 版本、去重快照、指令过期/重试/确认、解绑、密码修改和限制日志。无公网流量或实际资源变更。
- Web：TypeScript 检查与 Astro 构建通过；本地 HTTPS 下，Chromium/Playwright 验证 390px 的注册、一次性码、真实 D1 数据、ECharts 绘制，以及 1280px 溢出检查；规则保存与设备合同客户端回执联调通过。截图署名“回归测试 / HTTPS contract fixture”，不是真机数据。

Android `:app:lintDebug` 通过（0 项错误、11 项警告）；日志、Lint 报告、JUnit XML 和浏览器截图见同包 `evidence/`。

## 0.1.1 · 续验报告（2026-11-25）

0.1.0 一节是历史基线，以下是 0.1.1 的结果。本版是调试测试包，不能作为完成设备验收或正式分发的凭据。

| 阶段 | 本轮实际文件变更 | 本轮验收、缺口和下一步 |
|---|---|---|
| 0 · 巡检 | 无项目源文件变更 | 从独立仓库 `c66797da7a06e501121cb195b4d74a1e7c60fac0` 续做，未改其他工程。确认主机只有 1 个逻辑 CPU、约 1.9 GiB RAM，KVM 不可用。下一步改用满足 AVD 要求的主机或已授权测试机。 |
| 1 · 本机统计 | `android/app/src/main/java/dev/screentime/MainActivity.kt` | 在真实应用列表加「设置限额」入口并带入包名；统计、Room 和归档代码未改。用量 JVM 单测 5/5。下一步以秒表、分屏和重启复核系统事件覆盖率及持久化。 |
| 2 · 本机规则 | `android/core/src/main/kotlin/dev/screentime/core/Policy.kt`、`android/core/src/test/kotlin/dev/screentime/core/PolicyTest.kt`、`android/app/src/main/java/dev/screentime/Controls.kt` | 修复特殊日期跨夜时段按开始日判断；当天额度仍按当天生效。增加设备/单应用 15/30/60 分钟的本地临时额度，以及只解除该应用规则 30 分钟的选项。新增两个 JVM 回归，策略 5/5；验证不会把单应用解除扩大到设备或其他包。设备 UI、权限、覆盖层、断网、到期、重启均待实机。 |
| 3 · Worker / D1 | 无源文件变更 | TypeScript、真实本地 D1 集成 8/8、Wrangler dry-run 通过；不是公网部署。锁定的本地 workerd 将兼容日期回落到 `2025-11-18`，生产前应在隔离环境验证实际配置。 |
| 4 · Web | 无源文件变更 | TypeScript、Astro 生产构建与 390/1280px Chromium 本地 HTTPS 烟测通过。回执由测试客户端提交。CSV、定期报告、解锁审批及权限异常通知仍是预留项。 |
| 5 · 联调 | 无产品源文件变更；新增启动及烟测证据 | Chromium 联真实本地 D1，覆盖注册、绑定、绘制、写入策略、发命令、夹具回执。首次重跑因本地 Worker 未注入测试 `AUTH_PEPPER` 返回 503；改用临时 `--env-file` 后通过。无 Android 回执、真实 FCM、隔离公网环境或已授权真机联调。下一步按 [隔离环境验收手册](STAGING.md) 在测试环境完成闭环。 |
| 6 · 交付 | `.gitignore`、`android/app/build.gradle.kts`、`README.md`、`docs/TESTS.md`、`docs/STAGING.md` | 将 Android 版本改为 `0.1.1` / code 2；构建 Debug APK，校验 APK 签名、版本和证据归档。正式签名、发布审核及生产加固未做。不推送或部署。 |

Android 总计 10/10 JVM 单测通过，`assembleDebug` 与 `lintDebug` 通过（0 错误，11 警告）。本轮尝试为：

1. emulator 37.3.10.0 + API 29 Google APIs x86_64 镜像，1 核，启动前因最低 2 核宿主检查被拒绝。
2. 同版本走软件 TCG（`-accel off`），仍在相同的 2 核宿主检查被拒绝。
3. 官方 emulator 35.4.9.0 归档通过 SHA-256 校验并解包，也在兼容性检查失败；其日志将核心数输出为 `requires 1 ... only 2 available`，与现场 `nproc=1` 不一致，不用该字符串倒推机器配置。三次均未启动 Android。ADB 未列出设备，未执行 APK 安装；没有 Android 截图、权限行为、前台拦截、通话白名单、重启或离线实测。

本地 HTTPS 证书只在 Chromium 测试里忽略证书错误，没有放宽 APK 信任策略。未改用户云资源，没有产生付费承诺。当前第一验收阻塞是可启动的 AVD 或已授权设备；真实 FCM 另需授权的独立 Firebase 与 Worker/D1 配置。可在设备上先测纯本地功能，不依赖公网。

## 0.1.2 · 统计、离线规则和指令续验（2026-11-25）

| 阶段 | 本轮文件 | 已完成与待做 |
|---|---|---|
| 0 · 环境 | 无 | 续接 `8e4e5b3` 的独立本地工程，无远端。当前环境仍为单核、无 KVM、ADB 无设备；没有重复之前失败的启动尝试。 |
| 1 · 统计 | `UsageStore.kt`、`Usage.kt`、`ResilienceTest.kt`、`docs/PRIVACY.md` | 检测同一开机内的较大调钟。向前跳过不确定区间，向后不重放已提交区间。时钟差值测试通过；系统真实事件覆盖、OEM 和跨时区实机表现仍待验证。 |
| 2 · 限制 | `LimitService.kt`、`ResilienceTest.kt` | 单次采集失败时继续使用已持久化的额度和定时规则，不补假数据；权限撤销仍退出覆盖层。启用已同步策略的暂停截止时间。JVM 验证纯规则判定，Android 服务和覆盖层未作设备验证。 |
| 3 · 指令 | `Sync.kt`、`CommandClock.kt`、`ResilienceTest.kt` | 在送达确认前及本地写入前检查期限；按单调时间保守估算服务器时间。已有本地回执不重放副作用，重试回执前确认本地状态可写盘。期限测试及 8 项 Worker/D1 集成通过。Android 真实网络抖动中的持久化及回执仍待实机。 |
| 4 · Web | 无界面改动 | TypeScript、Astro 构建与 390px / 1280px Chromium 本地 HTTPS 烟测重新通过。配对、D1 数据、策略和命令状态通过；命令由测试客户端回执。 |
| 5 · 联调 | `.github/workflows/android-runtime.yml`、`android/scripts/emulator-smoke.sh`、`docs/STAGING.md` | 已准备 KVM runner 上的安装、首启、权限缺失和进程重启烟测；YAML 可解析，shell 语法检查通过，工作流尚无运行结果。真机两端、真实 FCM、整机重启、断网及授权状态切换未验收。 |
| 6 · 交付 | `.gitignore`、`README.md`、`android/app/build.gradle.kts`、`docs/TESTS.md` | Android 10+ Debug APK 版本 0.1.2 / code 3；13/13 JVM 单测、构建、Lint（0 错误、11 警告）及 APK v2 签名验证通过。Worker dry-run 通过。不等于正式发行、远端部署或设备验收。 |

下一步先在本项目专用仓库运行 CI，或使用获准的 Android 10+ 测试设备做本机验收。首启烟测不自动授予设备权限，不能替代系统设置里的权限、分屏、离线限制、整机重启及紧急入口验收；公网指令与真实 FCM 另需获准的隔离 Worker/D1 和 Firebase 项目。无推送、部署或付费操作。


## CI 证据辅助脚本回归

`python3 android/scripts/ci/test_runtime_helpers.py` 在宿主运行三项回归：无空值远程参数的无障碍重置；Android 10 数值 / Android 15 名称覆盖层解析及无效证据拒绝；从真实 SQLite WAL 拷贝尚未 checkpoint 的 Room 表与记录。ADB 传输由窄化夹具替代，测试执行实际 shell 辅助函数。这些测试只能验证取证工具，不能代替 Android 设备限制或权限验收。

API 29 复验发现 `adb shell settings put ... ""` 丢失空参数而报 `Bad arguments`，以及 `run-as test` 无独立可执行文件造成 WAL 漏拷；已分别改为 `settings delete` 和远程 `sh` 内置文件判断。失败运行保留，后续设备结果另见集中验收报告。
