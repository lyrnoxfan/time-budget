# 隔离环境验收手册

这是操作手册，不是部署记录。使用新资源和已授权的测试设备。不要复用博客、聊天室等项目的 Worker、数据库、Firebase 凭证、域名或生产数据；不升级付费套餐。云端环境准备不妨碍先在飞行模式测试 Android 本地功能。

## 选择验收环境

- 本地：优先用一台用户明确授权的 Android 10+ 测试机；也可使用有 KVM/硬件虚拟化、至少 2 核且能为 AVD 分配 2 GiB 内存的主机。用 `emulator -accel-check` 核对加速，`adb devices -l` 和 `adb shell getprop sys.boot_completed` 确认目标机已就绪，才开始安装。多设备时使用 `adb -s <serial>` 指定测试机。
- 涉及 FCM：使用具有可用 Google Play 服务的设备或 Google APIs / Google Play 模拟器镜像。准备一台较新 API 的设备覆盖侧载权限限制，一个 API 29 环境覆盖最低支持版本。普通权限只能由设备使用者手动授予；不要用命令替代同意。无 Play 服务时只验收 REST 路径。
- 先记录包 SHA-256、版本、Android/API、系统时区、设备型号及测试时间。不得用真实紧急号码发起测试呼叫；只确认拨号应用和必要系统入口可达。

## 设备验证顺序

1. 用 `adb install -r time-budget-0.1.2-debug.apk` 安装（仅限同签名测试更新；不要卸载带用户数据的既有安装），打开「时光预算」。验证拒绝权限不会显示假零值，系统授权后回到应用能重新采集；分别检查设备活跃、应用前台、亮屏三种口径。
2. 手动在两款非系统应用各停留一段可计时的时间，锁屏一次，重开应用后核对榜单、小时分布和历史；若宿主支持分屏，同一时段设备累计不能变成两应用之和。真实数据有系统事件延迟，不要求秒值完全等于秒表。
3. 对测试应用设置短日限额，在设备端明确启用限制并手动授予无障碍。超过限额时应看到原因和剩余额度；检查系统设置、拨号和桌面能进入。为目标应用增加 15 分钟，检查只改该应用的额度，再单独检查 30 分钟解除及到期恢复（按真实计时，不修改系统时钟冒充通过）。
4. 关掉 Wi‑Fi 和移动数据，重复本地规则触发；分别正常结束应用进程、重启并解锁后，再进已限制的测试应用和历史页，确认规则及历史仍在。分别撤销、恢复使用情况与无障碍权限，记录实际提示、限制状态和恢复时间。
5. 以两测试账号和两设备分别绑定脱敏数据。浏览器修改策略，记录服务端版本、设备已应用版本和实际效果。切断设备网络并发指令：不得显示「已执行」；恢复时查实际 `待发送 → 已送达 → 已执行/失败`，另测自然过期、重复拉取、回执中断、解绑与权限不足。排除后台轮询或手动同步后才可把一次同步归因于 FCM。
6. 记录每例通过、失败、不可测、证据文件及时间。只保存净化后的截图和日志，遮盖邮件地址、设备标识、绑定码及令牌；夹具结果单独标注。

## Cloudflare 与 FCM

1. 获准后，在 Cloudflare 账户新建独立测试 Worker 名称及 D1 名称，先确认仍是免费计划及测试量在额度内；建立 D1 后把新库的名称和 ID 配入隔离配置，并确认 Wrangler 指向目标账户。用与其他环境完全分开的 `AUTH_PEPPER`；先 dry-run，再只对新测试 D1 应用远端迁移及部署。用新 HTTPS 域名注册测试账号，不把本地开发证书信任配置带入 Android。
2. 在授权的独立 Firebase 项目登记 APK 实际包名，按 README 给构建传入客户端配置。FCM HTTP v1 使用专用服务账号，授予发送消息所需的最小权限；只通过 Cloudflare Secret 保存服务端 JSON，绝不放进源码、聊天、日志或 APK。没有凭证时不发送 FCM，不以本地模拟当作真实通知。
3. 验证同一设备的两个路径：先使用手动 REST 同步确认基线；再等待设备注册 FCM token，发只含 `type=sync` 的测试提示，分别核对服务端接受、设备收到/安排同步、设备从 REST 获取策略或指令、持久化与返回回执。发送服务接受不代表设备送达，更不代表执行。测试完成撤销测试设备令牌及不再使用的 FCM 凭证，按授权清理独立测试资源。

官方参考：[Cloudflare Workers 额度](https://developers.cloudflare.com/workers/platform/pricing/) · [D1 额度](https://developers.cloudflare.com/d1/platform/pricing/) · [FCM 费用](https://firebase.google.com/products/cloud-messaging) · [FCM HTTP v1](https://firebase.google.com/docs/cloud-messaging/send/v1-api)。

### 不依赖云账号的安装冒烟

已有本项目专用 GitHub 仓库时，可在 Actions 手动运行 `Android emulator smoke`；它在带 KVM 的临时 Android 35 模拟器上安装、启动、检查真实的权限缺失提示，并在结束应用进程后再次检查。也可用已启动的专用模拟器直接运行 `ANDROID_SERIAL=emulator-5554 bash android/scripts/emulator-smoke.sh`。它不会代用户授予权限，也不替代获得授权后的限制、整机重启或 FCM 验收。需有可用的仓库和 runner 配额。留存 `android-emulator-evidence` 中的 XML、截图和日志。
