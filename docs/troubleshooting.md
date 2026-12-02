# 故障排查

| 现象 | 检查 |
|---|---|
| HTTPS 验证失败 | 确认地址和证书 SAN 匹配、证书链完整、设备时间正确、CA 为系统信任。若证书颁给域名，使用该域名。 |
| 登录 401/429 | 核对 VPS 管理密钥是否已轮换，确认代理保留 Authorization，429 时等待约 60 秒。 |
| 登录成功但实时连接失败 | 检查 HTTPS 代理的 WebSocket Upgrade 和空闲超时。 |
| API 502/503 | `sudo systemctl status mc-vps-manager` 与 `sudo journalctl -u mc-vps-manager -n 80`。确认凭据文件存在、前置防火墙服务成功、API 仅绑定 8765 loopback。 |
| 游戏状态是「服务运行 · 游戏响应未知」 | 检查 RCON 是否在 127.0.0.1:25575 可用、凭据文件是否匹配，游戏是否已完成 Forge 初始化。若模组替换 `list` 输出，需要适配输出解析。 |
| systemd 操作失败 | 核对 `polkit.service`、规则文件、服务账号和 `minecraft.service` 状态。管理 API 在 100 秒后报告调用超时，原 systemd 作业可能仍在执行。 |
| 日志不可读 | 核对 `/opt/minecraft/logs/latest.log` 是否为常规文件，且服务用户可读。用 `getfacl /opt/minecraft/logs/latest.log` 检查，必要时对当前文件重新授予 `setfacl -m u:mc-vps-manager:r--`。 |
| 实时网速为 N/A | 检查 `ip -4 route show default`、网卡链路和配置中的 `MCVPS_INTERFACE`，确认有两次有效采样。手动调整后重启管理服务。 |
| vnStat 没有历史 | 检查 `systemctl status vnstat`、`vnstat --iflist` 和 `vnstat --json h 2 -i ens3`（使用实际网卡），新数据库需要累积数据。 |
| Android 无通知 | 检查系统通知权限、服务器告警频道、阈值及系统后台限制。 |

## 本地回归检查

在 `backend/` 的虚拟环境安装 `requirements.txt` 及 `pytest httpx2` 后执行 `python -m pytest -q`。测试使用临时凭据与替身，覆盖认证、日志、操作边界和单位换算。真实 VPS 的 Forge、polkit、vnStat 和代理可按上述检查项在部署后验收。

真机验收时可先测试登录、总览、每小时历史、日志筛选和 `list` 等只读功能。计划维护时再测试重启并观察确认弹窗及重启通知。
