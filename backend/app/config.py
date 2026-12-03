import os
from pathlib import Path

CREDENTIALS = Path(os.environ.get("CREDENTIALS_DIRECTORY", "/etc/mc-vps-manager"))
INTERFACE = os.environ.get("MCVPS_INTERFACE", "")
# 服务端版本标签。留空表示不显示；FORGE_VERSION 为空时不读取 Forge 的 tick 统计。
MINECRAFT_VERSION = os.environ.get("MCVPS_MC_VERSION", "1.20.1")
FORGE_VERSION = os.environ.get("MCVPS_FORGE_VERSION", "47.4.28")
JAVA_VERSION = os.environ.get("MCVPS_JAVA_VERSION", "17")
LOG_PATH = Path("/opt/minecraft/logs/latest.log")
CAPACITY_MBPS = 10.0
SAMPLE_SECONDS = 2
