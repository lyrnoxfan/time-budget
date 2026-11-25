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
