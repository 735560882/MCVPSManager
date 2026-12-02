#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"

if [[ ! -d /opt/minecraft || ! -x /opt/mcrcon/mcrcon ||
      ! -f /root/.mc-rcon-password || -L /root/.mc-rcon-password ]]; then
    echo '缺少 /opt/minecraft、mcrcon 或 root 专用 RCON 密码文件。' >&2
    exit 1
fi
python3 - <<'PY'
from pathlib import Path
p = Path("/root/.mc-rcon-password")
s = p.stat()
if s.st_uid != 0 or s.st_mode & 0o077:
    raise SystemExit("RCON 密码文件须归 root 所有，且仅 root 有访问权限")
try:
    password = p.read_text().rstrip("\r\n")
except (OSError, UnicodeError):
    raise SystemExit("RCON 密码文件不可读或编码无效") from None
if not password or "\x00" in password:
    raise SystemExit("RCON 密码文件为空或包含无效字符")
PY
if [[ "$(systemctl show minecraft.service -p LoadState --value)" != loaded ]] || ! id mc >/dev/null; then
    echo '未检测到预期的 minecraft.service 或 mc 用户。' >&2
    exit 1
fi
apt-get update
apt-get install -y --no-install-recommends python3-venv vnstat iproute2 curl acl nftables polkitd logrotate
if ! getent passwd "$ACCOUNT" >/dev/null; then
    useradd --system --user-group --no-create-home --home-dir "$PREFIX" --shell /usr/sbin/nologin "$ACCOUNT"
fi
if [[ "$(id -u "$ACCOUNT")" == 0 ]] || ! getent group "$ACCOUNT" >/dev/null; then
    echo '管理服务需要独立的非 root 系统用户和同名组。' >&2
    exit 1
fi
install -d -m 0755 "$PREFIX" "$PREFIX/releases"
install -d -m 0700 "$CONF"
if [[ ! -f "$CONF/config.env" ]]; then
    nic="${1:-$(ip -4 route show default | awk 'NR == 1 {for (i=1;i<NF;i++) if ($i=="dev") {print $(i+1); break}}')}"
    if [[ ! "$nic" =~ ^[[:alnum:]_.:-]{1,15}$ || ! -d "/sys/class/net/$nic" || "$nic" == lo ]]; then
        echo '无法识别公网网卡，请传入网卡名称。' >&2
        exit 1
    fi
    printf 'MCVPS_INTERFACE=%s\nMCVPS_AUDIT=/var/log/mc-vps-manager/audit.jsonl\n' "$nic" > "$CONF/config.env"
    chmod 0600 "$CONF/config.env"
fi
python3 - <<'PY'
import os
from pathlib import Path
import secrets
from tempfile import NamedTemporaryFile
target = Path("/etc/mc-vps-manager/admin-key")
if not target.exists():
    with NamedTemporaryFile(dir=target.parent, delete=False) as stream:
        stream.write(secrets.token_urlsafe(48).encode() + b"\n")
        stream.flush()
        os.fsync(stream.fileno())
    os.replace(stream.name, target)
PY
install -m 0644 "$SOURCE/deploy/mc-vps-manager.service" "/etc/systemd/system/$SERVICE"
install -m 0644 "$SOURCE/deploy/mc-vps-rcon-guard.service" /etc/systemd/system/mc-vps-rcon-guard.service
install -m 0644 "$SOURCE/deploy/mc-vps-rcon-guard.nft" /etc/mc-vps-rcon-guard.nft
install -m 0644 "$SOURCE/deploy/49-mc-vps-manager.rules" /etc/polkit-1/rules.d/49-mc-vps-manager.rules
install -m 0644 "$SOURCE/deploy/logrotate" /etc/logrotate.d/mc-vps-manager
systemctl daemon-reload
systemctl enable mc-vps-rcon-guard.service
systemctl restart mc-vps-rcon-guard.service
nft list chain inet mc_vps_rcon_guard input >/dev/null
systemctl enable --now vnstat.service
nic="$(sed -n 's/^MCVPS_INTERFACE=//p' "$CONF/config.env")"
if [[ "$nic" =~ ^[[:alnum:]_.:-]{1,15}$ ]] && ! vnstat -i "$nic" --json >/dev/null 2>&1; then
    vnstat --add -i "$nic"
fi
if [[ -d /opt/minecraft/logs ]]; then
    setfacl -m "u:$ACCOUNT:--x" /opt/minecraft /opt/minecraft/logs
    setfacl -m "d:u:$ACCOUNT:r--" /opt/minecraft/logs
    if [[ -f /opt/minecraft/logs/latest.log && ! -L /opt/minecraft/logs/latest.log ]]; then
        setfacl -m "u:$ACCOUNT:r--" /opt/minecraft/logs/latest.log
    fi
fi
activate_release
systemctl enable "$SERVICE"
echo '管理密钥保存在 /etc/mc-vps-manager/admin-key。请通过可信的私密传输导入 APP。'
echo '请按 docs/deployment.md 配置 HTTPS 入口。'
