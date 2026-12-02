# VPS 部署

从可信渠道把项目复制到 VPS。在 Ubuntu 24.04 上从项目根目录执行：

```bash
sudo bash deploy/install.sh
```

默认取 IPv4 默认路由的首个网卡。多网卡环境可在首次安装时传入实际公网网卡名：

```bash
sudo bash deploy/install.sh ens3
```

脚本安装 Python venv、vnStat 和部署工具，建立独立的 `mc-vps-manager` 用户，生成随机管理密钥，为其建立独立的 API 服务，并启用仅拦截外部 25575/TCP 的规则。Minecraft 的 JVM、服务单元、配置文件和现有 SSH/游戏端口维持原设置。日志目录已有的情况下，脚本增加目录穿越 ACL、当前日志读权限及供后续日志继承的默认 ACL。标准 Forge 日志轮转可继承权限，若其他程序以 0600 创建或重置 ACL，按故障排查调整。管理服务安装在 `/opt/mc-vps-manager/current`，系统配置在 `/etc/mc-vps-manager`。

安装完成后，用受信任的 SFTP 或秘密管理器，通过已有 SSH 身份验证安全传输 `/etc/mc-vps-manager/admin-key` 给管理员；该文件仅 root 可读，可由 root 转交到管理员自己拥有的临时 0600 文件。避免用 `cat`、命令行参数或调试日志显示秘密，并在导入后清理临时文件。Android 应用的服务器地址必须与证书匹配。

## HTTPS

API 只监听 `127.0.0.1:8765`。把现有 HTTPS 反向代理的一个网站指向该端口，转发 `Authorization` 和 WebSocket Upgrade。应用使用 HTTPS 网站根地址，无路径前缀。

- 推荐将自有域名解析到 VPS 公网 IP，由 Caddy 或现有代理签发可信 TLS 证书。示例见 [Caddy 配置](../deploy/https.Caddyfile.example)。若现有代理占用 80 或 443，合并对应站点配置并按原代理流程重载。
- 若直接使用 IP 形式的 HTTPS 地址，证书须包含该 IP 的 SAN，且证书链受 Android 系统信任。若 CA/ACME 客户端支持公网 IP 证书，配置其自动续期，短期证书尤其需要续期监控。
- 在代理上限制请求体（建议 16 KiB）、连接并发、认证失败请求速率，并建议为管理站点禁用含认证头或请求正文的日志。限制只应用于管理站点。代理 WebSocket 空闲超时应大于 60 秒。
- 可选 Nginx 站点配置见 [示例](../deploy/https.nginx.conf.example)。使用实际域名、证书路径，并确保 443 已由当前代理正常监听。

## 防火墙

在现有防火墙或云安全组中允许 443/TCP；如果证书采用 HTTP-01，允许 80/TCP 给现有代理。保留现有 22/TCP 和 25565/TCP 规则。禁止向公网转发 8765 或开放 25575/TCP。安装的 inet 规则同时覆盖 IPv4 和 IPv6，保留 loopback 访问。检查规则的无凭据命令：

```bash
sudo nft list chain inet mc_vps_rcon_guard input
sudo ss -ltn '( sport = :8765 or sport = :25575 )'
```

Forge 可能显示 25575 监听在通配地址，公网数据包由该规则拦截。若现有防火墙重载会执行 `flush ruleset`，把此保护纳入现有持久防火墙配置，或同步重启 `mc-vps-rcon-guard.service`。云安全组也应阻断 25575。

## 更新、卸载

获取新版项目后执行 `sudo bash deploy/upgrade.sh`。脚本建立独立版本目录，健康检查失败时切回上版 API。已安装的部署配置和密钥由安装脚本管理。若新版包含部署文件改动，审查差异后再次运行 `install.sh`。旧版本目录可在确认回滚无需求后由管理员清理。

```bash
sudo bash deploy/uninstall.sh --confirm
```

卸载会删除 API、认证密钥和对应 polkit 授权。审计日志、vnStat、RCON 防火墙及独立账户保留。随后由管理员从现有 HTTPS 代理中删除该 API 站点。
