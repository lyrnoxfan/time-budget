# 时光预算 · Android 使用时长管理

独立 Android 应用、Astro/React Web 控制台和 Cloudflare Worker/D1 API。适合自用或设备使用者明确同意的管理，不是远程锁机、监控工具或不可绕过的家长控制。测试数据只存在于隔离测试数据库，不含在运行界面或发行数据中。

| 目录 | 内容 |
|---|---|
| `android/core` | 纯 Kotlin 使用事件投影、自然周期与本地策略引擎、JVM 单测 |
| `android/app` | Android 10+（API 29）的 Kotlin、Compose、Room、WorkManager、OkHttp、FCM；统计、限制、可选配对 |
| `backend` | Worker TypeScript REST API、D1 迁移、Miniflare/D1 测试 |
| `web` | Astro 静态载入、React 操作面板、ECharts、响应式 CSS |

## 快速开始：不联网也可以看本机统计

1. 安装 Debug APK（测试包，不能作为正式发行包）。打开「时光预算」，由手机使用者在系统设置里打开「使用情况访问权限」。首次采集覆盖范围不等于整天，缺失范围不是零。
2. 如需限制，先在「本机限制」添加规则并明确启用，再在 Android 无障碍设置手动开启「时光预算限制服务」。某些 Android 13+ 设备对侧载应用默认限制无障碍；若设备不允许授权，只使用统计，不尝试绕过系统。
3. 部署好个人后端且确定信任后，才在 Web 登录、生成一次性绑定码。手机「网页绑定」中输入完整的 HTTPS 根地址、名称和绑定码，并确认授权。Web 显示的是手机报告的状态；推送成功只意味着发出了同步提示，不代表送达或执行。
4. 可从手机应用关闭限制、暂停 15 分钟、到系统设置撤销权限、卸载或解绑。电话/紧急功能/系统界面优先放行。解绑不等于自动删除服务器已有历史（见隐私说明）；若设备离线，手机可能继续执行已缓存规则，仍可随时在本机关闭。

## Android 开发

- JDK 17、SDK platform 35、build-tools 35.0.0、Gradle 8.10.2（已提供 Wrapper）。设置 `ANDROID_HOME` 或 IDE 生成 `android/local.properties`。
- 从 `android/` 运行 `./gradlew :core:test :app:lintDebug :app:assembleDebug`；输出 `app/build/outputs/apk/debug/app-debug.apk`。可用 `adb install -r app/build/outputs/apk/debug/app-debug.apk` 安装到已授权调试设备。
- APK 默认不含 Firebase 配置；网页绑定后，手机上的「立即同步」和 WorkManager 网络恢复/周期同步不依赖 FCM。周期任务最短约 15 分钟，实际由 Android 调度，不能保证送达时限。
- 要打开 FCM，在自己的 Firebase 项目登记 `dev.screentime` Android 客户端并在构建时设置 `-Pfirebase_app_id=… -Pfirebase_api_key=… -Pfirebase_project_id=… -Pfirebase_sender_id=…`。这是 Firebase 客户端配置，不是服务端密钥。手机有对应 Google Play 服务且绑定后才初始化客户端；无 Google Play 服务时使用 REST 同步。公开分发前检查 Android、OEM 和分发渠道的无障碍/设备管理及隐私披露规则。

## Web 与后端部署

需要 Node 24 与 pnpm 11（使用冻结锁文件）。Web 静态文件和 `/api/*` 走同一域名，无跨域配置。

```sh
cd web
pnpm install --frozen-lockfile
ASTRO_TELEMETRY_DISABLED=1 pnpm run build
cd ../backend
pnpm install --frozen-lockfile
pnpm run check
pnpm test
pnpm run preview:build
```

本地模拟：在 `backend/.dev.vars` 设置 `AUTH_PEPPER`（至少 32 个随机字符），用 `pnpm exec wrangler d1 migrations apply time-budget --local` 初始化隔离 SQLite；运行 `pnpm exec wrangler dev --local-protocol https`，在浏览器打开 `https://localhost:8787`。浏览器测试可使用本地开发证书；不要把放行该证书或 HTTP 的设置带到 Android 安装包。API 不接受生产 HTTP；`LOCAL_DEV=1` 仅用于回环 HTTP 的开发诊断，不用于生产。不要拿旧的聊天或博客 Worker、数据库来测试。

远程部署前，先在自己的 Cloudflare 账户建立新的 D1（如 `pnpm exec wrangler d1 create time-budget`），把输出 ID 填入 `backend/wrangler.toml`；默认占位 ID 不可部署生产。用 `pnpm exec wrangler secret put AUTH_PEPPER` 写入至少 32 字符随机字符串（丢失或更换会让既有密码无法校验，生产需独立保管）；执行 `pnpm exec wrangler d1 migrations apply time-budget --remote` 并运行 `pnpm exec wrangler deploy`。使用 Cloudflare HTTPS 域名，注册新账号前验证有正确且独立的数据库绑定，禁止在公开站点复用开发凭证。

如启用 FCM，确保启用了 Firebase Cloud Messaging HTTP v1 API，给专用服务账号授予发送消息所需权限，用 `pnpm exec wrangler secret put FIREBASE_SERVICE_ACCOUNT` 写入包含 `project_id`、`client_email`、`private_key` 的服务端 JSON。服务端密钥不应进入仓库、APK、日志或前端。FCM 只发送 `type=sync` 唤醒提示，不发送策略、命令、账号或应用数据。公开站点还应配置滥用防控、备份及数据保留策略；首版注册不发送邮件验证或重置链接，不把邮箱当作已验证身份。

API/状态定义见 [docs/API.md](docs/API.md)，统计、权限和数据说明见 [docs/PRIVACY.md](docs/PRIVACY.md)，实际结果与待做设备验收见 [docs/TESTS.md](docs/TESTS.md)。

## 0.1.1 验收入口

本机统计的应用列表可直接进入指定应用的限额编辑；「本机限制」可为设备或所选应用增加额度，也可仅解除所选应用规则 30 分钟。增加额度不会自动跳过定时规则；解除 App 规则不会解除设备级暂停。报告与设备验收清单见 [docs/TESTS.md](docs/TESTS.md)；隔离发布及真实 FCM 验收见 [docs/STAGING.md](docs/STAGING.md)。
