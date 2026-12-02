# MC VPS Manager

原生 Android 客户端和单独部署的 FastAPI 服务，用于监控与管理 Ubuntu 24.04 上的 Minecraft Forge 1.20.1 服务器。

- [VPS 安装、升级、HTTPS 和防火墙](docs/deployment.md)
- [安全和凭据处理](docs/security.md)
- [REST 与 WebSocket API](docs/api.md)
- [Android Debug 与 Release 构建](docs/android.md)
- [故障排查与验证](docs/troubleshooting.md)

## 工程

| 路径 | 内容 |
|---|---|
| `android/` | Android Studio 工程，Kotlin、Compose Material 3、MVVM、Retrofit、OkHttp、WorkManager |
| `backend/` | FastAPI、psutil、vnStat 历史、systemd 和 mcrcon 集成 |
| `deploy/` | Ubuntu 部署脚本、systemd、polkit、nftables、logrotate 配置 |

## 目标 VPS

| 项目 | 值 |
|---|---|
| 地址 / 系统 | 服务器公网 IP 或域名 / Ubuntu 24.04 |
| 资源 / 公网带宽 | 4 vCPU、8 GB RAM、40 GB SSD、10 Mbps |
| 服务器 | Minecraft Java 1.20.1、Forge 47.4.28、Java 17 |
| 服务 / 目录 / 运行用户 | `minecraft.service` / `/opt/minecraft` / `mc` |
| 端口 | 25565/TCP 游戏，25575/TCP RCON 本机访问 |
| JVM | `-Xms2G -Xmx5G` |
| 游戏设置 | `online-mode=false`、最大玩家 10、视距 6、模拟距离 4、压缩阈值 256 |
| RCON | `/opt/mcrcon/mcrcon`，系统服务从 `/root/.mc-rcon-password` 装载凭据 |

Minecraft、Forge 与 Java 版本标签来自上述目标配置。实时状态来自 systemd 和 RCON。TPS 和 MSPT 取自 Forge 的 `forge tps` 整体统计，无法识别时显示 N/A。JVM 堆缺少专用采样接口，显示 N/A。进程 RSS 是操作系统测量的内存值。CPU 温度取决于 VPS 是否暴露传感器。


## 后端测试

在 `backend/` 目录创建虚拟环境后，可安装测试依赖并运行测试：

```bash
python3 -m venv .venv
. .venv/bin/activate
python -m pip install -r requirements-dev.txt
pytest -q
```

## 发布到 GitHub 前

文档和 Android 默认地址均使用占位符（`your-server.example.com`、`203.0.113.10`），请替换为自己的域名或 IP。仓库不应包含真实管理密钥、RCON 密码、TLS 私钥、签名密钥或本地配置文件。
