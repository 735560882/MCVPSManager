import socket
import threading
import time
from collections import deque

import psutil

from . import config


def counter_delta(previous, current):
    if any(new < old for old, new in zip(previous, current)):
        return None
    return tuple(new - old for old, new in zip(previous, current))


class Monitor:
    def __init__(self):
        self.previous = None
        self.previous_cpu = []
        self.network = deque()
        self.cpu = deque()
        self.snapshot = {}
        self.lock = threading.Lock()

    def sample(self):
        now = time.monotonic()
        cpu_times = psutil.cpu_times(percpu=True)
        cores = []
        if len(self.previous_cpu) == len(cpu_times):
            for old, new in zip(self.previous_cpu, cpu_times):
                fields = [field for field in new._fields if field not in ("guest", "guest_nice")]
                elapsed = sum(max(0, getattr(new, field) - getattr(old, field)) for field in fields)
                idle = max(0, new.idle - old.idle) + max(0, new.iowait - old.iowait)
                cores.append(max(0, min(100, (elapsed - idle) / elapsed * 100)) if elapsed else 0)
        self.previous_cpu = cpu_times
        ram = psutil.virtual_memory()
        swap = psutil.swap_memory()
        disk = psutil.disk_usage(str(config.LOG_PATH.parent.parent))
        temps = psutil.sensors_temperatures()
        cpu_temps = [item.current for key in ("coretemp", "k10temp", "zenpower", "cpu_thermal")
                     for item in temps.get(key, []) if item.current is not None]
        interfaces = psutil.net_io_counters(pernic=True, nowrap=False)
        nic = interfaces.get(config.INTERFACE)
        link = psutil.net_if_stats().get(config.INTERFACE)
        try:
            index = socket.if_nametoindex(config.INTERFACE)
        except OSError:
            index = None
        up = down = None
        with self.lock:
            if nic and link and link.isup and index is not None:
                counts = (nic.bytes_sent, nic.bytes_recv)
                if self.previous:
                    start, old, previous_index = self.previous
                    delta = counter_delta(old, counts) if previous_index == index else None
                    elapsed = now - start
                    if delta is not None and 0 < elapsed <= 10:
                        tx, rx = delta
                        up, down = (tx * 8 / elapsed / 1e6, rx * 8 / elapsed / 1e6)
                        self.network.append((start, now, tx, rx))
                    else:
                        self.network.clear()
                self.previous = now, counts, index
            else:
                self.previous = None
                self.network.clear()
            while self.network and self.network[0][1] <= now - 900:
                self.network.popleft()
            windows = {}
            for seconds in (60, 300, 900):
                cutoff = now - seconds
                tx = rx = covered = 0
                for start, end, sent, received in self.network:
                    overlap = max(0, end - max(start, cutoff))
                    fraction = overlap / (end - start)
                    tx += sent * fraction
                    rx += received * fraction
                    covered += overlap
                windows[str(seconds)] = dict(tx=int(tx), rx=int(rx), covered_seconds=round(covered, 1))
            cpu = sum(cores) / len(cores) if cores else None
            if self.cpu and now - self.cpu[-1][0] > 10:
                self.cpu.clear()
            self.cpu.append((now, cpu))
            while self.cpu and self.cpu[0][0] < now - 3660:
                self.cpu.popleft()
            self.snapshot = dict(
                timestamp=time.time(), cpu=cpu, cores=cores, temperature=max(cpu_temps, default=None),
                ram=dict(used=ram.total - ram.available, total=ram.total, percent=ram.percent),
                disk=dict(used=disk.used, total=disk.total, percent=disk.percent),
                swap=dict(used=swap.used, total=swap.total, percent=swap.percent),
                uptime=max(0, time.time() - psutil.boot_time()), load=list(psutil.getloadavg()),
                network=dict(interface=config.INTERFACE, link_up=link.isup if link else None,
                             upload_mbps=up, download_mbps=down, capacity_mbps=config.CAPACITY_MBPS,
                             utilization=max(up, down) / config.CAPACITY_MBPS * 100 if up is not None else None,
                             drops_in=nic.dropin if nic else None, drops_out=nic.dropout if nic else None,
                             windows=windows))

    def read(self, cpu_threshold=85, cpu_seconds=120):
        with self.lock:
            start = None
            for timepoint, value in reversed(self.cpu):
                if value is None or value < cpu_threshold:
                    break
                start = timepoint
            sustained = bool(start is not None and self.cpu[-1][0] - start >= cpu_seconds
                             and time.monotonic() - self.cpu[-1][0] <= 10)
            return {**self.snapshot, "cpu_sustained": sustained}

