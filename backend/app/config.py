import os
from pathlib import Path

CREDENTIALS = Path(os.environ.get("CREDENTIALS_DIRECTORY", "/etc/mc-vps-manager"))
INTERFACE = os.environ.get("MCVPS_INTERFACE", "")
LOG_PATH = Path("/opt/minecraft/logs/latest.log")
CAPACITY_MBPS = 10.0
SAMPLE_SECONDS = 2
