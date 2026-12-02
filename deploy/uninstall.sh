#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
if [[ "${1:-}" != "--confirm" ]]; then
    echo '使用 --confirm 删除管理程序和认证密钥。审计日志、vnStat 与 RCON 防火墙会保留。' >&2
    exit 1
fi
systemctl disable --now "$SERVICE" 2>/dev/null || true
rm -f -- "/etc/systemd/system/$SERVICE" /etc/polkit-1/rules.d/49-mc-vps-manager.rules
systemctl daemon-reload
if command -v setfacl >/dev/null && id "$ACCOUNT" >/dev/null 2>&1; then
    for path in /opt/minecraft /opt/minecraft/logs; do
        if [[ -d "$path" ]]; then setfacl -x "u:$ACCOUNT" "$path" 2>/dev/null || true; fi
    done
    if [[ -d /opt/minecraft/logs ]]; then
        setfacl -x "d:u:$ACCOUNT" /opt/minecraft/logs 2>/dev/null || true
        find /opt/minecraft/logs -maxdepth 1 -type f -exec setfacl -x "u:$ACCOUNT" {} + 2>/dev/null || true
    fi
fi
rm -rf -- "$PREFIX" "$CONF"
echo '管理服务已卸载。请从 HTTPS 代理移除此 API 对应的站点配置。'
