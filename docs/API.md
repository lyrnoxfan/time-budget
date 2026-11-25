# `/api/v1` 约定

JSON；写入带 `Content-Type: application/json`。所有响应 `Cache-Control: no-store`，错误体 `{"error":"代码"}`。用户凭 `__Host-time_session` Secure/HttpOnly/SameSite Strict Cookie，手机凭 `Authorization: Bearer <token>`。两种凭证不互用。禁止把凭证、绑定码或备份数据写入日志。所有服务端时间字段为 Unix 毫秒；统计日使用 `YYYY-MM-DD`。

| 方法及路径 | 权限 | 输入或行为 |
|---|---|---|
| `POST /auth/register` | 未登录 | `email`, `name`, `password`（12–128 字符） |
| `POST /auth/login` | 未登录 | `email`, `password`；返回用户资料并设置 Cookie |
| `GET /auth/me` | 用户 | `id`, `name`, `email` |
| `POST /auth/logout` | 用户 | 结束当前会话 |
| `POST /auth/password` | 用户 | `current`, `next`；撤销用户已有会话，不撤销设备 |
| `POST /devices/pair-code` | 用户 | 创建一次性 10 分钟绑定码 |
| `POST /devices/pair` | 绑定码 | `code`, `name`, `model`, `android`；返回设备 ID 与仅此次返回的设备令牌 |
| `GET /devices`, `GET /devices/{id}` | 用户 | 管理列表或设备详情；`seen` 是最后一次心跳 |
| `DELETE /devices/{id}` | 用户 | 撤销绑定、令牌及待执行命令 |
| `POST /devices/{id}/detach` | 对应手机 | 本机发起解绑 |
| `GET /devices/{id}/policy` | 用户或对应手机 | 最新 `{version, policy}`，初始版本 0 |
| `PUT /devices/{id}/policy` | 用户 | `{baseVersion,policy}`，冲突返回 409；不是赋予系统管理权限 |
| `POST /devices/{id}/heartbeat` | 对应手机 | `applied`, `usageAccess`, `accessibility`, `restriction`, `push`, `zone`；返回 `serverNow` |
| `POST /devices/{id}/usage` | 对应手机 | `{revision,snapshots}`；最多 7 天，较新版本替换快照，重复不叠加 |
| `GET /devices/{id}/usage?from=DAY&to=DAY` | 用户 | 设备日趋势和区间应用汇总；日期差至多 92 天 |
| `POST /devices/{id}/commands` | 用户 | `{requestId,kind,minutes?,pkg?}`；`requestId` 是 UUID，同一内容重试复用 ID |
| `GET /devices/{id}/commands` | 用户或对应手机 | 用户看历史，手机看未完成队列；读队列不等于送达 |
| `POST /commands/{id}/ack` | 对应手机 | `{status,result?}`；先 `delivered`，再 `executed`/`failed`；终态重复回执可重试 |
| `POST /devices/{id}/enforcements` | 对应手机 | `{events:[{id,at,pkg,reason}]}`，最多 50 条，按 UUID 去重 |
| `GET /devices/{id}/logs` | 用户 | 设备相关管理操作与已同步限制界面记录 |

策略例子（包名为空表示设备级）：

```json
{"baseVersion":0,"policy":{"whitelist":["com.example.reader"],"rules":[{"id":"226e32cd-b9c6-45a1-a33c-89ac64cfc53a","pkg":null,"period":"DAY","limitMinutes":120,"enabled":true},{"id":"1fd2425e-6313-4aa7-83c6-6a6a2daa71df","pkg":"com.example.game","period":"WEEK","limitMinutes":null,"enabled":true,"days":[1,2,3,4,5],"from":1380,"until":420}]}}
```

`from`/`until` 为当地日内分钟（半开区间）；跨午夜的星期按时段起始日；`date` 可额外限定匹配日。用量快照为 `{day, deviceMs, screenMs, coverageMs, hours, apps}`；`hours` 必须是 24 个毫秒值且总和等于设备使用时长；`apps` 元素为 `{pkg,label,ms,entries}`。单个应用区间允许与其他应用重叠，设备时长不叠加。

命令 `stop` 添加一小时可撤销的限制状态，`resume` 清除这次远程暂停但不删除规则，`extend` 为设备用量上限追加 15 / 30 / 60 分钟（有效期同长），`release_app` 暂时解除该应用专属规则 30 分钟（不解除设备级规则），`sync` 更新策略版本。命令过期前没有设备回执，不会变成“已执行”。`executed` 对限制操作表示手机完成本地持久化；不保证当前前台窗口被挡住。`limit_displayed` 是另外的设备事件。


## 应用目录与历史用量

- 设备凭证：`POST /api/v1/devices/{id}/apps` 上传当前可启动应用目录 `{apps:[{pkg,label}],replace?:boolean}`；默认 replace=true 替换当前目录，后续分批用 replace=false 合并，最多 1000 项/请求。
- 主控会话：`GET /api/v1/devices/{id}/apps` 返回该设备最近同步的应用目录；账号/设备权限与用量接口一致。目录与历史用量标签分开保存，卸载应用不会改写历史记录。
- 主控历史：`GET /api/v1/devices/{id}/usage?from=YYYY-MM-DD&to=YYYY-MM-DD` 支持最多 92 天日期跨度；较早历史需分段查询。只能返回服务端已收到并保留的天记录。
- Android 同步会回补本机 Room 中仍保留的历史日期；首次安装之前、系统 UsageEvents 已清除且未落入 Room 的时段无法恢复；权限缺失期间不再推进本机采集水位，恢复权限后尝试读取仍保留的最近 24 小时事件。超出系统保留范围或已清除的事件无法恢复，不会伪造为零或估算值。
