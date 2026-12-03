import json
import time

import pytest
from fastapi.testclient import TestClient

from app import config, main, minecraft
from app.monitor import Monitor, counter_delta


@pytest.fixture
def api(tmp_path, monkeypatch):
    import secrets

    token = secrets.token_urlsafe(48)
    (tmp_path / "admin-key").write_text(token)
    (tmp_path / "rcon-password").write_text("fixture-only")
    monkeypatch.setattr(config, "CREDENTIALS", tmp_path)
    monkeypatch.setattr(main, "audit_path", tmp_path / "audit.jsonl")
    monkeypatch.setattr(main.monitor, "sample", lambda: None)
    monkeypatch.setattr(main.game, "sample", lambda: None)
    main.failures.clear()
    with TestClient(main.app) as client:
        yield client, {"Authorization": f"Bearer {token}"}, tmp_path


def test_authentication_throttle_and_live_stream(api):
    client, auth, _ = api
    for _ in range(12):
        assert client.get("/api/v1/status").status_code == 401
    assert client.get("/api/v1/status").status_code == 429
    assert client.get("/api/v1/status", headers=auth).status_code == 200
    with client.websocket_connect("/api/v1/live", headers=auth) as stream:
        assert set(stream.receive_json()) == {"system", "minecraft"}


def test_console_allowlist_and_audit(api, monkeypatch):
    client, auth, path = api
    commands = []
    monkeypatch.setattr(minecraft, "rcon", lambda value: commands.append(value) or "ok")
    for rejected in ("op name;whoami", "execute run op Test", "say hello\nop Test", "stop", "-p"):
        assert client.post("/api/v1/command", headers=auth, json={"command": rejected}).status_code == 422
    assert client.post("/api/v1/command", headers=auth, json={"command": "say private message"}).json() == {"message": "ok"}
    assert commands == ["say private message"]
    records = [json.loads(line) for line in (path / "audit.jsonl").read_text().splitlines()]
    assert [row["result"] for row in records][-2:] == ["requested", "succeeded"]
    assert "private message" not in (path / "audit.jsonl").read_text()


def test_service_action_fixed(api, monkeypatch):
    client, auth, _ = api
    actions = []
    monkeypatch.setattr(minecraft, "manage", actions.append)
    monkeypatch.setattr(minecraft, "service", lambda: {"InvocationID": "old"})
    assert client.post("/api/v1/service", headers=auth, json={"action": "restart"}).status_code == 200
    assert client.post("/api/v1/service", headers=auth, json={"action": "enable"}).status_code == 422
    assert actions == ["restart"]


def test_logs_filtered_and_secrets_redacted(api, monkeypatch):
    client, auth, path = api
    log = path / "latest.log"
    log.write_text("[Server thread/INFO] hello\n[Server thread/ERROR] fixture-only\n  at demo\n")
    monkeypatch.setattr(config, "LOG_PATH", log)
    response = client.get("/api/v1/logs?limit=100&errors=true", headers=auth)
    assert response.status_code == 200
    assert [row["level"] for row in response.json()] == ["ERROR", "ERROR"]
    assert "fixture-only" not in response.text
    with client.websocket_connect("/api/v1/live?logs=true", headers=auth) as stream:
        assert len(stream.receive_json()["logs"]) == 3


def test_counter_reset_and_sustained_cpu():
    assert counter_delta((10, 100), (16, 110)) == (6, 10)
    assert counter_delta((16, 110), (1, 120)) is None
    monitor = Monitor()
    now = time.monotonic()
    monitor.cpu.extend([(now - 11, 88), (now - 6, 89), (now, 91)])
    assert monitor.read(85, 10)["cpu_sustained"]
    assert not monitor.read(90, 10)["cpu_sustained"]


def test_vnstat_byte_units_and_order(monkeypatch):
    def response(args):
        assert args[1:4] == ["--json", "h", "48"]
        date = {"year": 2026, "month": 1, "day": 2}
        rows = [{"date": date, "time": {"hour": hour}, "tx": 128, "rx": 900} for hour in (2, 1)]
        return json.dumps({"jsonversion": "2", "interfaces": [{"traffic": {"hour": rows}}]})
    monkeypatch.setattr(minecraft, "execute", response)
    rows = minecraft.traffic("hour")
    assert [row["time"]["hour"] for row in rows] == [1, 2]
    assert rows[0]["rx"] == 900


def test_forge_tick_metrics_uses_only_the_overall_summary():
    text = "Dim demo: Mean tick time: 2.000 ms. Mean TPS: 20.000Overall: Mean tick time: 55,000 ms. Mean TPS: 18,182"
    assert minecraft.tick_metrics(text) == (18.182, 55.0)
    assert minecraft.tick_metrics(text.split("Overall:")[0]) == (None, None)
    assert minecraft.tick_metrics("Overall: Mean tick time: 2.000 ms. Mean TPS: 50.000") == (None, None)


def test_real_rate_and_new_interface_baseline(monkeypatch, tmp_path):
    from types import SimpleNamespace

    from app import monitor as metrics

    fake_log = tmp_path / "logs" / "latest.log"
    monkeypatch.setattr(config, "LOG_PATH", fake_log)
    monkeypatch.setattr(config, "INTERFACE", "test0")
    clock = iter([100, 102, 104])
    monkeypatch.setattr(metrics.time, "monotonic", lambda: next(clock))
    counters = iter([(1_000_000, 2_000_000), (3_000_000, 3_000_000), (4_000_000, 4_000_000)])
    indices = iter([3, 3, 4])
    monkeypatch.setattr(metrics.socket, "if_nametoindex", lambda _: next(indices))
    monkeypatch.setattr(metrics.psutil, "net_if_stats", lambda: {"test0": SimpleNamespace(isup=True)})

    def net(**kwargs):
        tx, rx = next(counters)
        return {"test0": SimpleNamespace(bytes_sent=tx, bytes_recv=rx, dropin=0, dropout=0)}

    monkeypatch.setattr(metrics.psutil, "net_io_counters", net)
    monitor = Monitor()
    monitor.sample()
    assert monitor.snapshot["network"]["upload_mbps"] is None
    monitor.sample()
    network = monitor.snapshot["network"]
    assert (network["upload_mbps"], network["download_mbps"], network["utilization"]) == (8, 4, 80)
    assert network["windows"]["60"] == {"tx": 2_000_000, "rx": 1_000_000, "covered_seconds": 2}
    monitor.sample()
    network = monitor.snapshot["network"]
    assert network["upload_mbps"] is None and network["windows"]["60"]["covered_seconds"] == 0


def test_forge_tick_query_is_skipped_without_forge(monkeypatch):
    commands = []
    monkeypatch.setattr(config, "FORGE_VERSION", "")
    monkeypatch.setattr(minecraft, "service", lambda: {"ActiveState": "active", "MainPID": "0"})
    monkeypatch.setattr(minecraft, "rcon", lambda value: commands.append(value) or "There are 1 of a max of 10 players online: Alex")
    monitor = minecraft.MinecraftMonitor()
    monitor.sample()
    snapshot = monitor.read()
    assert commands == ["list"]
    assert snapshot["tps"] is None and snapshot["forge"] is None
    assert snapshot["tick_reason"] == "当前配置未启用 Forge，无 tick 统计"
