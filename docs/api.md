# API v1

公共访问方式为经过可信证书验证的 HTTPS / WSS。下表路径均以 `/api/v1` 开头，请求均要求 `Authorization: Bearer <管理密钥>`。POST 使用 `application/json`。

| 方法 | 路径 | 参数或请求体 | 返回 |
|---|---|---|---|
| GET | `/status` | `cpu_threshold` 1–100，默认 85；`cpu_seconds` 10–3600，默认 120 | 系统与 Minecraft 快照 |
| GET | `/systemd` | 无 | ActiveState、SubState、MainPID、ActiveEnterTimestamp、Result、InvocationID |
| GET | `/traffic/{period}` | `hour`、`day`、`month` | 最多 48 小时、31 天或 12 个月条目 |
| GET | `/logs` | `limit` 100–500，默认 200；`errors` 默认 false | 日志数组，每条是 `{level,text}` |
| POST | `/service` | `{"action":"start"}`，可取 start、stop、restart | `{message}`，systemd 完成后返回 |
| POST | `/command` | `{"command":"list"}` | `{message}`，内容是 mcrcon 响应 |
| WS | `/live` | 复用 CPU 参数；`logs=true` 时推送日志；`limit` 同 REST | 约每 2 秒服务器推送一次，不需发送客户端数据 |

控制台允许 `list`、`save-all`、`say <消息>`、`op <玩家>`、`deop <玩家>`、`whitelist list`、`whitelist add <玩家>`、`whitelist remove <玩家>`。游戏返回的业务提示直接显示，比如玩家不存在。停止和重启可能中断玩家连接。

## 字段与单位

- 快照包含 `system` 和 `minecraft`。后者包含 `state`、`players`、`online`、`maximum`、`configured_maximum`、`process`、版本、不可用性能指标和近期 `events`。事件 `kind` 为 `stopped` 或 `restarted`。事件缓存在 API 内存中。
- `system` 包含 `cpu`、`cores`、`cpu_sustained`、`temperature`、`ram`、`swap`、`disk`、`uptime`、`load`、`timestamp` 和 `network`。百分比为 0–100，用量为字节，运行时间为秒，时间戳为 Unix 秒。
- `network.upload_mbps` 和 `download_mbps` 为十进制 Mbps（每秒百万比特）。`utilization` 取较忙方向速度除以 10 Mbps，允许超过 100%。`drops_in/out` 是网卡丢弃计数，端到端丢包率需独立测量。
- `network.windows` 的 `60`、`300`、`900` 键给出 `tx`、`rx` 字节以及 `covered_seconds`。网卡断开、计数回退或采样间隔过长后重新积累。边界采样按重叠时间比例估算。
- vnStat 历史以 `{date,time,tx,rx}` 表示，速度和流量分别采集。历史日期以 VPS 本地时间为准。
- TPS 和 MSPT 来自 `forge tps` 的 Overall 汇总，仅在能够验证输出结构时使用。JVM RSS 为字节。进程 CPU 以单个核心为 100%，因此多线程 Java 可能超过 100%。空值表示没有数据，启动初期对象可能为空。
- WebSocket 在日志改变时附带 `logs`，读取失败时附带 `log_error`。日志为最新文件尾部快照，最多扫描 2 MiB，单行截断至 8192 字符。

常见状态码 401 密钥无效、429 认证限流、409 管理操作正忙、422 请求不符合约束、503 本机依赖或采集失败。响应错误通常为 `{detail}`。WebSocket 握手拒绝时返回 403。管理请求出现超时后，先查询实际服务状态再决定是否重试。
