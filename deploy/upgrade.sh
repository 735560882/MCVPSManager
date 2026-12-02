#!/usr/bin/env bash
set -euo pipefail
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"
if [[ ! -L "$PREFIX/current" || ! -f "$CONF/admin-key" ]]; then
    echo '请先执行 install.sh。' >&2
    exit 1
fi
activate_release
