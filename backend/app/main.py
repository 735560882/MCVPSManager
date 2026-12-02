import asyncio
import hmac
import json
import logging
import os
import time
from collections import deque
from contextlib import asynccontextmanager, suppress
from pathlib import Path
from threading import Lock
from typing import Literal

from fastapi import Depends, FastAPI, HTTPException, Query, Request, WebSocket, WebSocketDisconnect
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel, Field

from . import config, minecraft
from .monitor import Monitor

monitor = Monitor()
game = minecraft.MinecraftMonitor()
logger = logging.getLogger("uvicorn.error")
failures = deque(maxlen=12)
auth_lock = Lock()
audit_lock = Lock()
audit_path = Path(os.environ.get("MCVPS_AUDIT", "/var/log/mc-vps-manager/audit.jsonl"))


async def collect(sample, delay):
    while True:
        try:
            await asyncio.to_thread(sample)
        except Exception:
            logger.warning("监控采集失败，将重试")
        await asyncio.sleep(delay)


@asynccontextmanager
async def lifespan(app):
    key = (config.CREDENTIALS / "admin-key").read_bytes().strip()
    if len(key) < 40:
        raise RuntimeError("管理密钥配置不符合要求")
    app.state.key = key
    tasks = [asyncio.create_task(collect(monitor.sample, 2)),
             asyncio.create_task(collect(game.sample, 8))]
    try:
        yield
    finally:
        for task in tasks:
            task.cancel()
        await asyncio.gather(*tasks, return_exceptions=True)


app = FastAPI(title="MC VPS Manager API", lifespan=lifespan, docs_url=None,
              redoc_url=None, openapi_url=None)


def auth_status(connection):
    values = connection.headers.getlist("authorization")
    value = values[0].encode() if len(values) == 1 else b""
    if hmac.compare_digest(value, b"Bearer " + connection.app.state.key):
        return 200
    now = time.monotonic()
    with auth_lock:
        while failures and failures[0] <= now - 60:
            failures.popleft()
        if len(failures) == failures.maxlen:
            return 429
        failures.append(now)
    return 401


def authorized(request: Request):
    status = auth_status(request)
    if status != 200:
        headers = {"Retry-After": "60"} if status == 429 else {"WWW-Authenticate": "Bearer"}
        raise HTTPException(status, "认证限流" if status == 429 else "管理密钥无效", headers=headers)


@app.exception_handler(RequestValidationError)
async def invalid_request(request, error):
    return JSONResponse({"detail": "请求字段或范围无效"}, status_code=422)


@app.exception_handler(minecraft.Unavailable)
async def unavailable(request, error):
    return JSONResponse({"detail": str(error)}, status_code=503)


def audit(operation, result):
    record = {"timestamp": time.time(), "actor": "admin-key", "operation": operation, "result": result}
    with audit_lock:
        with audit_path.open("a", encoding="utf-8") as output:
            output.write(json.dumps(record) + "\n")
            output.flush()
            os.fsync(output.fileno())


def operate(operation, callback):
    if not minecraft.operation_lock.acquire(blocking=False):
        audit(operation, "busy")
        raise HTTPException(409, "另一项管理操作正在执行")
    try:
        audit(operation, "requested")
        try:
            result = callback()
        except minecraft.Unavailable:
            audit(operation, "failed_or_timed_out")
            raise
        audit(operation, "succeeded")
        return result
    finally:
        minecraft.operation_lock.release()


def snapshot(cpu_threshold=85, cpu_seconds=120):
    return {"system": monitor.read(cpu_threshold, cpu_seconds), "minecraft": game.read()}


@app.get("/api/v1/status", dependencies=[Depends(authorized)])
def status(cpu_threshold: int = Query(85, ge=1, le=100), cpu_seconds: int = Query(120, ge=10, le=3600)):
    return snapshot(cpu_threshold, cpu_seconds)


@app.get("/api/v1/systemd", dependencies=[Depends(authorized)])
def unit_status():
    return minecraft.service()


@app.get("/api/v1/traffic/{period}", dependencies=[Depends(authorized)])
def history(period: Literal["hour", "day", "month"]):
    return minecraft.traffic(period)


@app.get("/api/v1/logs", dependencies=[Depends(authorized)])
def logs(limit: int = Query(200, ge=100, le=500), errors: bool = False):
    return minecraft.read_logs(limit, errors)


class ServiceRequest(BaseModel):
    action: Literal["start", "stop", "restart"]


@app.post("/api/v1/service", dependencies=[Depends(authorized)])
def manage(body: ServiceRequest):
    def action():
        game.expect(body.action)
        minecraft.manage(body.action)
        return {"message": "systemd 操作已完成，游戏就绪状态以 RCON 为准"}
    return operate(body.action, action)


class CommandRequest(BaseModel):
    command: str = Field(min_length=1, max_length=180)


@app.post("/api/v1/command", dependencies=[Depends(authorized)])
def command(body: CommandRequest):
    value = body.command
    if not minecraft.COMMAND.fullmatch(value):
        audit("console", "rejected")
        raise HTTPException(422, "仅支持 list、save-all、say、op、deop 和 whitelist")
    parts = value.split(" ")
    operation = "console:" + " ".join(parts[:2] if parts[0] == "whitelist" else parts[:1])
    return operate(operation, lambda: {"message": minecraft.rcon(value)})


@app.websocket("/api/v1/live")
async def live(socket: WebSocket, cpu_threshold: int = Query(85, ge=1, le=100),
               cpu_seconds: int = Query(120, ge=10, le=3600), logs: bool = False,
               limit: int = Query(200, ge=100, le=500)):
    if auth_status(socket) != 200:
        await socket.close(code=1008)
        return
    await socket.accept()
    last_logs = None
    try:
        while True:
            frame = snapshot(cpu_threshold, cpu_seconds)
            if logs:
                try:
                    current = await asyncio.to_thread(minecraft.read_logs, limit)
                    if current != last_logs:
                        frame["logs"] = current
                        last_logs = current
                except minecraft.Unavailable as error:
                    frame["log_error"] = str(error)
                    last_logs = None
            await asyncio.wait_for(socket.send_json(frame), timeout=10)
            try:
                await asyncio.wait_for(socket.receive_text(), timeout=2)
            except TimeoutError:
                pass
            else:
                await socket.close(code=1008)
                return
    except (WebSocketDisconnect, TimeoutError, OSError):
        with suppress(RuntimeError, OSError):
            await socket.close()
