import json
import os
import re
import stat
import subprocess
import threading
import time
from collections import deque

import psutil

from . import config

SYSTEMCTL = "/usr/bin/systemctl"
UNIT = "minecraft.service"
ACTIONS = {"start", "stop", "restart"}
PLAYER = r"[A-Za-z0-9_]{1,16}"
COMMAND = re.compile(
    rf"(?:list|save-all|op {PLAYER}|deop {PLAYER}|whitelist (?:list|(?:add|remove) {PLAYER})|say [^\x00-\x1f\x7f]{{1,160}})"
)
TICK_SUMMARY = re.compile(
    r"Overall: Mean tick time: ([0-9]+[.,][0-9]{3}) ms\. Mean TPS: ([0-9]+[.,][0-9]{3})(?![0-9.,])"
)
operation_lock = threading.Lock()


class Unavailable(RuntimeError):
    pass


def execute(args, env=None, timeout=8):
    try:
        result = subprocess.run(args, env=env, capture_output=True, text=True,
                                errors="replace", timeout=timeout, check=True)
        return result.stdout.strip()
    except (OSError, subprocess.SubprocessError):
        raise Unavailable("本机服务调用失败或超时") from None


def rcon(command):
    try:
        password = (config.CREDENTIALS / "rcon-password").read_text().rstrip("\r\n")
    except OSError:
        raise Unavailable("RCON 凭据不可读") from None
    if not password or "\x00" in password:
        raise Unavailable("RCON 凭据为空")
    result = execute(["/opt/mcrcon/mcrcon", "-H", "127.0.0.1", "-P", "25575", command],
                     env={"PATH": "/usr/bin:/bin", "MCRCON_PASS": password})
    return result.replace(password, "[已隐藏]")



def tick_metrics(text):
    # Forge includes per-dimension rows. Only the overall sample represents the server.
    matches = TICK_SUMMARY.findall(text)
    if len(matches) != 1:
        return None, None
    mspt, tps = (float(value.replace(",", ".")) for value in matches[0])
    if 0 <= tps <= 20 and 0 < mspt <= 1_000_000:
        return tps, mspt
    return None, None

def manage(action):
    if action not in ACTIONS:
        raise ValueError("invalid service action")
    execute([SYSTEMCTL, "--no-ask-password", action, UNIT], timeout=100)


def service():
    keys = ("ActiveState", "SubState", "MainPID", "ActiveEnterTimestamp", "Result", "InvocationID")
    output = execute([SYSTEMCTL, "show", UNIT, *[f"--property={key}" for key in keys]])
    return dict(line.split("=", 1) for line in output.splitlines() if "=" in line)


def java_process(pid):
    root = psutil.Process(pid)
    for proc in [root, *root.children(recursive=True)]:
        try:
            if proc.name() == "java":
                return proc
        except psutil.Error:
            pass
    return None


def tick_reason(tps, count):
    if tps is not None:
        return None
    if not config.FORGE_VERSION:
        return "当前配置未启用 Forge，无 tick 统计"
    if count is None:
        return "服务未就绪，无 tick 统计"
    return "未取得 Forge 整体 tick 统计（命令不可用或输出格式不匹配）"


class MinecraftMonitor:
    def __init__(self):
        self.snapshot = {}
        self.events = deque(maxlen=128)
        self.lock = threading.Lock()
        self.proc = None
        self.invocation = None
        self.previous_state = None
        self.expected = None

    def expect(self, action):
        invocation = service().get("InvocationID") if action == "restart" else None
        with self.lock:
            self.expected = (action, invocation, time.monotonic() + 240)

    def sample(self):
        try:
            state = service()
        except Unavailable:
            state = {}
        running = state.get("ActiveState") == "active"
        players = count = maximum = None
        tps = mspt = None
        if running:
            try:
                match = re.search(r"There are (\d+) of a max of (\d+) players online:\s*(.*)", rcon("list"))
                if match:
                    count, maximum = int(match[1]), int(match[2])
                    players = [name.strip() for name in match[3].split(",") if name.strip()]
            except Unavailable:
                pass
            if count is not None and config.FORGE_VERSION:
                try:
                    tps, mspt = tick_metrics(rcon("forge tps"))
                except Unavailable:
                    pass
        process = None
        try:
            pid = int(state.get("MainPID", "0"))
            candidate = java_process(pid) if pid > 0 else None
            if candidate:
                if self.proc != candidate:
                    self.proc = candidate
                    self.proc.cpu_percent()
                    cpu = None
                else:
                    cpu = self.proc.cpu_percent()
                process = dict(pid=candidate.pid, cpu=cpu, rss=candidate.memory_info().rss,
                               started_at=candidate.create_time(), status=candidate.status())
            else:
                self.proc = None
        except (psutil.Error, ValueError):
            self.proc = None
        with self.lock:
            current = state.get("ActiveState")
            invocation = state.get("InvocationID")
            if self.expected and self.expected[2] < time.monotonic():
                self.expected = None
            expected, before, _ = self.expected or (None, None, 0)
            if current == "failed" and self.previous_state != "failed":
                self.events.append(dict(kind="stopped", timestamp=time.time()))
            elif current == "inactive" and self.previous_state in ("active", "activating", "deactivating") and expected not in ("stop", "restart"):
                self.events.append(dict(kind="stopped", timestamp=time.time()))
            if current == "inactive" and expected == "stop":
                self.expected = None
                self.invocation = None
            if running and count is not None and invocation:
                restarted = (expected == "restart" and invocation != before) or (
                    expected is None and self.invocation and invocation != self.invocation)
                if restarted:
                    self.events.append(dict(kind="restarted", timestamp=time.time()))
                    self.expected = None
                elif expected == "start":
                    self.expected = None
                self.invocation = invocation
            if current:
                self.previous_state = current
            self.snapshot = dict(state=state, rcon_available=count is not None, players=players,
                                 online=count, maximum=maximum, configured_maximum=10, process=process,
                                 minecraft=config.MINECRAFT_VERSION or None, forge=config.FORGE_VERSION or None,
                                 java=config.JAVA_VERSION or None,
                                 tps=tps, mspt=mspt, heap=None,
                                 tick_reason=tick_reason(tps, count),
                                 heap_reason="未配置 JVM 堆监控接口")

    def read(self):
        with self.lock:
            return {**self.snapshot, "events": list(self.events)}


def read_logs(limit, errors=False):
    try:
        fd = os.open(config.LOG_PATH, os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK)
        with os.fdopen(fd, "rb") as logfile:
            info = os.fstat(logfile.fileno())
            if not stat.S_ISREG(info.st_mode):
                raise Unavailable("日志路径不是常规文件")
            offset = max(0, info.st_size - 2 * 1024 * 1024)
            logfile.seek(offset)
            data = logfile.read(2 * 1024 * 1024)
    except OSError:
        raise Unavailable("无法读取 Minecraft latest.log") from None
    try:
        secret = (config.CREDENTIALS / "rcon-password").read_text().rstrip("\r\n")
    except OSError:
        raise Unavailable("日志脱敏凭据不可读") from None
    if not secret:
        raise Unavailable("日志脱敏凭据为空")
    lines = data.decode("utf-8", "replace").splitlines()
    if offset:
        lines = lines[1:]
    result = deque(maxlen=limit)
    level = "INFO"
    for line in lines:
        match = re.search(r"/(INFO|WARN|ERROR|FATAL|DEBUG|TRACE)\]", line)
        if match:
            level = "ERROR" if match[1] == "FATAL" else match[1]
        if not errors or level == "ERROR":
            result.append(dict(level=level, text=line.replace(secret, "[已隐藏]")[:8192]))
    return list(result)


def traffic(period):
    flags = {"hour": ("h", "hour", "48"), "day": ("d", "day", "31"),
             "month": ("m", "month", "12")}
    flag, key, limit = flags[period]
    try:
        payload = json.loads(execute(["/usr/bin/vnstat", "--json", flag, limit, "-i", config.INTERFACE]))
        source = payload["interfaces"][0]["traffic"][key]
        if str(payload.get("jsonversion")) != "2":
            raise ValueError
        return [dict(date=row["date"], time=row.get("time"), tx=int(row["tx"]), rx=int(row["rx"]))
                for row in sorted(source, key=lambda row: (
                    row["date"]["year"], row["date"]["month"], row["date"].get("day", 1),
                    row.get("time", {}).get("hour", 0)))]
    except (KeyError, ValueError, IndexError, TypeError):
        raise Unavailable("vnStat 历史暂不可用，等待该网卡累计数据") from None
