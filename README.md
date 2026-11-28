<h1 align="center">时光预算 · Time Budget</h1>

<p align="center">一款面向 Android 的使用时长管理工具：本机统计用量、按规则限制应用，并通过 Web 控制台与 Worker 后端远程查看与下发策略。</p>

<p align="center">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.1.10-7F52FF?logo=kotlin&logoColor=white">
  <img alt="Android" src="https://img.shields.io/badge/Android-API%2029%2B-3DDC84?logo=android&logoColor=white">
  <img alt="Astro" src="https://img.shields.io/badge/Astro-7-FF5D01?logo=astro&logoColor=white">
  <img alt="React" src="https://img.shields.io/badge/React-19-61DAFB?logo=react&logoColor=black">
  <img alt="TypeScript" src="https://img.shields.io/badge/TypeScript-5.9-3178C6?logo=typescript&logoColor=white">
  <img alt="Cloudflare Workers" src="https://img.shields.io/badge/Cloudflare%20Workers-F38020?logo=cloudflare&logoColor=white">
  <img alt="Cloudflare D1" src="https://img.shields.io/badge/Cloudflare%20D1-F38020?logo=cloudflare&logoColor=white">
</p>

## 📝 简介

时光预算是由**独立 Android 应用**、**Astro/React Web 控制台**和 **Cloudflare Worker/D1 API** 三部分组成的开源项目。它在设备使用者亲手授权的前提下，读取系统使用情况数据、展示用量趋势，并按规则对应用或设备设置时长限制。

它适合自用，或设备使用者明确同意的管理场景；**不是远程锁机、监控或不可绕过的家长控制工具**，使用者可随时在手机上关闭限制、撤销权限或解绑。测试数据只存在于隔离测试数据库，不包含在运行界面或发行数据中。

## ✨ 功能特性

- **本机用量统计**：基于系统使用情况访问权限，按应用、按小时统计前台使用与设备活跃时长，展示日/周/月趋势。
- **本地策略引擎**：纯 Kotlin 实现使用事件投影、自然周期计算与本地规则判定，配套 JVM 单元测试。
- **本机限制**：为设备或所选应用添加额度、启用规则；通过无障碍服务执行限制，支持暂停与临时解限。
- **可选网页绑定**：手机与自建后端配对后，可在 Web 控制台查看状态并下发同步、暂停、延长额度等命令。
- **REST 同步**：手机经 HTTPS 与 Worker API 同步用量快照、策略与命令回执，推送仅作为可选的唤醒提示（FCM）。
- **Web 控制台**：Astro 静态站点加载 + React 交互面板，使用 ECharts 渲染用量图表，响应式布局。
- **隐私优先**：默认不上传本机数据，绑定并经用户确认后才上传；设备令牌以 Android Keystore 加密，服务端只存哈希。

## 🧱 技术栈 / 架构

| 层 | 技术 |
|---|---|
| Android | Kotlin 2.1、Jetpack Compose、Room、WorkManager、OkHttp、Firebase Cloud Messaging（可选），minSdk 29 / targetSdk 35 |
| 核心库 | 纯 Kotlin（JVM）用量投影与策略引擎 |
| Web | Astro 7、React 19、ECharts 6、TypeScript 5.9 |
| 后端 | Cloudflare Workers、TypeScript、Zod、Cloudflare D1（SQLite） |
| 构建工具 | Gradle 8.10.2（Wrapper）、pnpm 11、Node 24 |

## 🚀 快速开始 / 构建

### Android

需要 JDK 17、Android SDK platform 35 与 build-tools 35.0.0（Gradle Wrapper 已提供）。设置 `ANDROID_HOME`，或由 IDE 生成 `android/local.properties`。

```sh
cd android
./gradlew :core:test :app:lintDebug :app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug APK 为测试包，不能作为正式发行包。安装后由手机使用者亲手开启「使用情况访问权限」；如需限制，再手动开启无障碍服务。

### Web 与后端

需要 Node 24 与 pnpm 11（使用冻结锁文件）。Web 静态文件与 `/api/*` 部署在同一域名下，无跨域配置。

```sh
# 构建 Web 前端
cd web
pnpm install --frozen-lockfile
ASTRO_TELEMETRY_DISABLED=1 pnpm run build

# 校验并测试后端
cd ../backend
pnpm install --frozen-lockfile
pnpm run check
pnpm test
pnpm run preview:build
```

本地模拟：在 `backend/.dev.vars` 设置 `AUTH_PEPPER`（至少 32 个随机字符），初始化隔离 SQLite 后启动本地 Worker：

```sh
cd backend
pnpm exec wrangler d1 migrations apply time-budget --local
pnpm exec wrangler dev --local-protocol https
```

远程部署前，请在自有 Cloudflare 账户新建 D1，将输出 ID 填入 `backend/wrangler.toml`，用 `pnpm exec wrangler secret put AUTH_PEPPER` 写入密钥，再执行迁移与 `pnpm exec wrangler deploy`。API 与状态定义见 [docs/API.md](docs/API.md)，隐私与数据说明见 [docs/PRIVACY.md](docs/PRIVACY.md)。

## 📂 目录结构

```
time-budget/
├── android/
│   ├── core/        # 纯 Kotlin 用量投影与本地策略引擎（含 JVM 单测）
│   └── app/         # Android 应用：Compose、Room、WorkManager、OkHttp、FCM
├── backend/         # Cloudflare Worker TypeScript API、D1 迁移与 Miniflare/D1 测试
├── web/             # Astro 静态站点 + React 控制台 + ECharts
├── docs/            # API、隐私、测试与发布文档
└── .github/         # CI：构建校验、模拟器冒烟、签名发布工作流
```

## 📄 许可 / 致谢

- 本仓库当前未附带 `LICENSE` 文件；如后续添加，请以仓库中的许可证正文为准，本文档不新增或改变任何许可条款。
- 使用范围：本项目面向自用或设备使用者明确同意的管理，**不是远程锁机、监控工具或不可绕过的家长控制**。请遵守 Android、设备厂商与分发渠道关于无障碍、设备管理及隐私披露的相关规则。
- 统计与数据口径、权限说明见 [docs/PRIVACY.md](docs/PRIVACY.md)；设备验收结果见 [docs/TESTS.md](docs/TESTS.md)；隔离发布与真实 FCM 验收见 [docs/STAGING.md](docs/STAGING.md)。
