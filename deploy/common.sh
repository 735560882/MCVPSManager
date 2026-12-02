#!/usr/bin/env bash
set -euo pipefail
umask 077

if [[ $EUID != 0 ]]; then
    echo '请以 root 运行部署脚本。' >&2
    exit 1
fi

SOURCE="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
PREFIX=/opt/mc-vps-manager
CONF=/etc/mc-vps-manager
ACCOUNT=mc-vps-manager
SERVICE=mc-vps-manager.service
umask 022
exec 9>/run/lock/mc-vps-manager-deploy.lock
flock -x 9

activate_release() {
    local release old="" current="$PREFIX/current"
    release="$(mktemp -d "$PREFIX/releases/release.XXXXXXXX")"
    chmod 0755 "$release"
    cp -R "$SOURCE/backend/app" "$SOURCE/backend/requirements.txt" "$release/"
    if ! python3 -m venv "$release/.venv" ||
       ! "$release/.venv/bin/python" -m pip install --disable-pip-version-check -r "$release/requirements.txt" ||
       ! "$release/.venv/bin/python" -m compileall -q "$release/app" ||
       ! (cd "$release" && .venv/bin/python -c 'import app.main'); then
        rm -rf -- "$release"
        return 1
    fi
    if [[ -L "$current" ]]; then old="$(readlink "$current")"; fi
    ln -sfn "$release" "$PREFIX/.next"
    mv -Tf "$PREFIX/.next" "$current"
    if systemctl restart "$SERVICE" && wait_ready; then
        echo '管理 API 已在 127.0.0.1:8765 就绪。'
        return 0
    fi
    echo '新版本启动失败，正在还原 API 版本指针。' >&2
    if [[ -n "$old" ]]; then
        ln -sfn "$old" "$PREFIX/.next"
        mv -Tf "$PREFIX/.next" "$current"
        systemctl restart "$SERVICE" || true
    else
        systemctl stop "$SERVICE" || true
        rm -f -- "$current"
    fi
    rm -rf -- "$release"
    return 1
}

wait_ready() {
    local attempt
    for attempt in {1..20}; do
        if systemctl is-active --quiet "$SERVICE" &&
           [[ "$(curl --noproxy "*" -s -o /dev/null -w '%{http_code}' --max-time 2 http://127.0.0.1:8765/api/v1/status)" == 401 ]]; then
            return 0
        fi
        sleep 1
    done
    return 1
}
