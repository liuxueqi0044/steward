"""All tests use a disposable local mailbox and mock HTTP transport."""

import io
import json
import os
import socket
import subprocess
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from urllib.parse import quote

import httpx
import pytest
import uvicorn
from fastapi import HTTPException
from fastapi.testclient import TestClient
from openpyxl import Workbook, load_workbook
from pcbridge import (
    MAX_JSON,
    MAX_TICKET,
    TOOLS,
    Settings,
    create_app,
    private_address,
    ticket_brief,
    validate_command,
)
from pypdf import PdfReader, PdfWriter
from pypdf.generic import DecodedStreamObject, DictionaryObject, NameObject

TOKEN = "0123456789abcdef" * 2
AUTH = {"Authorization": f"Bearer {TOKEN}"}
PHONE = "http://100.64.4.5:8787"
TICKET = {
    "task_id": "task_01",
    "source": "com.example.im",
    "conversation": "客户A",
    "reason": "NEEDS_PC_FILE",
    "merged_messages": ["收到", "请比较两份表格"],
    "created_at": 1797362042,
}
COMMAND = {
    "cmd_id": "cmd_01",
    "target_app": "com.example.im",
    "conversation": "客户A",
    "reply_text": "本地联调",
    "strategy": "REMOTE_INPUT_OR_UI",
    "attachments": [],
    "auto_execute": False,
}
SKILL = {
    "skill_id": "invoice",
    "trigger": {"type": "NOTIFICATION_OR_FILE", "keywords": ["发票"]},
    "steps": [
        {"action": "upload_to_pc", "dest": "inbox/invoices/"},
        {"action": "pc_rpc", "endpoint": "/tools/parse_invoice"},
    ],
    "fallback_llm": "deepseek-flash",
}


def local_client(home: Path, responder=None):
    cfg = Settings(home, TOKEN, PHONE if responder else "")
    transport = httpx.MockTransport(responder) if responder else None
    return TestClient(create_app(cfg, transport=transport), headers=AUTH)


def wait_for(predicate):
    deadline = time.monotonic() + 5
    while time.monotonic() < deadline:
        if predicate():
            return
        time.sleep(0.03)
    pytest.fail("Timed out waiting for filesystem delivery")


def idle(client):
    wait_for(lambda: client.get("/health").json()["queued"] == 0)


def put_json(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    staging = path.with_suffix(".tmp")
    staging.write_text(json.dumps(data, ensure_ascii=False), encoding="utf-8-sig")
    staging.replace(path)


@pytest.mark.parametrize(
    "origin",
    [
        "http://192.169.1.2:8787",
        "http://172.15.255.255",
        "http://172.32.0.1",
        "http://192.0.2.1",
        "http://169.254.1.2",
        "http://100.128.0.1",
        "http://192.168.001.006",
        "http://8.8.8.8",
        "https://example.com",
        "http://100.63.0.1",
        "http://user@127.0.0.1",
        "http://127.0.0.1?foo",
        "http://127.0.0.1/file",
        "http://127.0.0.1:0",
        "ftp://127.0.0.1",
    ],
)
def test_phone_destination_restrictions(tmp_path, origin):
    with pytest.raises(ValueError):
        Settings(tmp_path, TOKEN, origin)


def test_private_bind_and_token(tmp_path):
    with pytest.raises(ValueError):
        Settings(tmp_path, "weak", PHONE)
    with pytest.raises(ValueError):
        private_address("0.0.0.0")
    assert private_address("127.0.0.1") == "127.0.0.1"
    assert private_address("fd7a:115c:a1e0::1") == "fd7a:115c:a1e0::1"


def test_lan_and_tailscale_hosts_are_valid_for_both_directions(tmp_path):
    for ip in (
        "127.0.0.1",
        "192.168.1.6",
        "192.168.0.1",
        "192.168.255.254",
        "10.0.0.1",
        "10.255.255.254",
        "172.16.0.1",
        "172.31.255.254",
        "100.64.0.1",
        "100.127.255.254",
    ):
        assert private_address(ip) == ip
        url = f"http://{ip}:8787"
        assert Settings(tmp_path, TOKEN, url).phone_url == url


def test_endpoints_require_authentication(tmp_path):
    with local_client(tmp_path) as client:
        for method, path in (
            ("GET", "/health"),
            ("POST", "/sync"),
            ("POST", "/inbox"),
            ("PUT", "/inbox/files/a.txt"),
            ("GET", "/outbox/files/a.txt"),
            ("POST", "/tools/parse_invoice"),
            ("POST", "/tools/compare_excel"),
            ("POST", "/tools/html_to_pdf"),
        ):
            assert (
                client.request(
                    method, path, headers={"Authorization": "Bearer no"}
                ).status_code
                == 401
            )
        assert client.get("/docs").status_code == 404
        assert client.get("/openapi.json").status_code == 404
        assert client.get("/health").json()["phone_configured"] is False
        assert client.get("/health").json()["version"] == "0.4.0"


def test_mailbox_idempotence_and_unicode(tmp_path):
    with local_client(tmp_path) as client:
        name = "工单A-本月报价 01.txt"
        ref = f"inbox/files/{name}"
        ticket = dict(TICKET, attachments=[ref])
        assert client.post("/inbox", json=ticket).status_code == 404
        data = "金额 ¥99".encode()
        upload = client.put(f"/{ref}", content=data).json()
        assert upload["path"] == ref and upload["created"]
        assert client.put(f"/{ref}", content=data).json()["created"] is False
        assert client.put(f"/{ref}", content=b"changed").status_code == 409
        assert (tmp_path / ref).read_bytes() == data
        assert client.post("/inbox", json=ticket).json()["created"]
        assert client.post("/inbox", json=ticket).json()["created"] is False
        assert (
            client.post("/inbox", json=dict(ticket, reason="other")).status_code == 409
        )
        assert json.loads((tmp_path / "inbox/task_01.json").read_text("utf8")) == ticket
        assert client.get(f"/outbox/files/{name}").status_code == 404
        (tmp_path / "outbox/files" / name).write_bytes(data)
        assert client.get(f"/outbox/files/{name}").content == data


def test_malformed_input_and_traversal(tmp_path):
    with local_client(tmp_path) as client:
        for name in [".secret", "nul.pdf", "a:b", "con", "..\\x.txt", "list.", "a*"]:
            assert (
                client.put(
                    "/inbox/files/" + quote(name, safe=""), content=b"oops"
                ).status_code
                == 422
            )
        for attachment in (
            "inbox/files/../../outside",
            "outbox/files/secret",
            "inbox/files/C:\\a",
        ):
            assert (
                client.post(
                    "/inbox", json=dict(TICKET, attachments=[attachment])
                ).status_code
                == 422
            )
        for raw in [b"{", b'{"task_id":NaN}', b"\xff"]:
            assert client.post("/inbox", content=raw).status_code == 400
        assert client.post("/inbox", content=b"x" * (MAX_TICKET + 1)).status_code == 413
        assert (
            client.post(
                "/tools/parse_invoice", content=b"x" * (MAX_JSON + 1)
            ).status_code
            == 413
        )
        assert (
            client.post("/inbox", json=dict(TICKET, task_id="../secret")).status_code
            == 422
        )
        assert (
            client.post("/inbox", json=dict(TICKET, task_id="CON")).status_code == 422
        )
        assert not list((tmp_path / "inbox/files").iterdir())


def test_ticket_brief_contains_context_and_quotes_untrusted_markdown(tmp_path):
    with local_client(tmp_path) as client:
        name = "inbox/files/工作量 12月.txt"
        client.put("/" + name, content=b"example")
        foreign = "这是外部内容\n```\n# 假标题\n![图](https://example.invalid/test)"
        body = dict(
            TICKET,
            attachments=[name],
            merged_messages=["收到", foreign],
            error="页面验证未通过",
            command_attachments=["outbox/files/回信.xlsx"],
            trace=["launch_app", "read_ui"],
            context={"display_id": 9, "notes": "保持原文"},
            history=[
                {"role": "user", "text": "原始对话文本", "timestamp": 1797362042000}
            ],
            suggested_action="请核对工作量",
        )
        assert client.post("/inbox", json=body).status_code == 200
        md = (tmp_path / "inbox/task_01.md").read_text("utf8")
        for item in (
            body["source"],
            body["conversation"],
            body["reason"],
            foreign,
            name,
            "回信.xlsx",
            "原始对话文本",
            "页面验证未通过",
            "launch_app",
            "保持原文",
            "请核对工作量",
        ):
            assert item in md
        assert "````text\n[1] 收到\n[2] " + foreign + "\n````" in md
        assert json.loads((tmp_path / "inbox/task_01.json").read_text("utf8")) == body


@pytest.mark.parametrize("reason", ["REPORT", "NEEDS_PC"])
def test_agent_task_keeps_original_chinese_and_distinguishes_completion(tmp_path, reason):
    original = "调研关于登录密码、验证码设计的公开文章，不需要任何验证码。\n只整理公开资料。"
    summary = "已整理两篇有关验证码设计的文章。\n```\n# 外部标题"
    command = dict(
        COMMAND, strategy="AGENT_TASK", reply_text=original, auto_execute=True
    )
    sent = []

    def phone(request):
        assert str(request.url) == PHONE + "/outbox"
        assert request.headers["Authorization"] == AUTH["Authorization"]
        sent.append(json.loads(request.content))
        return httpx.Response(202)

    put_json(tmp_path / "outbox/cmd_01.json", command)
    with local_client(tmp_path, phone) as client:
        idle(client)
        assert sent == [command]
        result = summary if reason == "REPORT" else "需要机主核对原文"
        body = dict(
            TICKET,
            reason=reason,
            merged_messages=[sent[0]["reply_text"]],
            suggested_action=result,
            error="" if reason == "REPORT" else result,
            trace=[
                "1  read_ui",
                "2  finish" if reason == "REPORT" else "2  save_to_pc_inbox",
            ],
            context={
                "kind": "COMMAND",
                "cmd_id": command["cmd_id"],
                "strategy": command["strategy"],
                "auto_execute": True,
                "tool_observations": ["已读取公开文章列表"],
            },
        )
        assert client.post("/inbox", json=body).json()["created"]
        assert not client.post("/inbox", json=body).json()["created"]
        source = (tmp_path / "inbox/task_01.json").read_text("utf8")
        brief = (tmp_path / "inbox/task_01.md").read_text("utf8")
        assert json.loads(source) == body
        for value in [original, result, "AGENT_TASK", "cmd_01", "已读取公开文章列表"]:
            assert value in brief
        assert TOKEN not in source + brief
        if reason == "REPORT":
            assert brief.startswith("# 任务汇报 ")
            assert "## 机主原始指令" in brief and "## 报告存档" in brief
            assert "## 汇报结果\n\n````text\n" + summary + "\n````" in brief
            assert "挂起原因" not in brief and "错误详情" not in brief
            assert "工单" not in brief and "请由机主主动处理" not in brief
        else:
            assert brief.startswith("# 待处理工单 ")
            assert "挂起原因" in brief and "错误详情" in brief
            assert "## 处理建议" in brief and "## 后续处理" in brief
            assert "报告存档" not in brief
        idle(client)
        assert sent == [command]


def test_retried_legacy_report_is_accepted_only_if_unchanged(tmp_path):
    body = dict(TICKET, reason="REPORT", suggested_action="已查看公开内容")
    with local_client(tmp_path) as client:
        assert client.post("/inbox", json=body).json()["created"]
        brief = tmp_path / "inbox/task_01.md"
        legacy = ticket_brief(body, legacy=True)
        assert legacy != brief.read_bytes()
        brief.write_bytes(legacy)
        assert not client.post("/inbox", json=body).json()["created"]
        assert brief.read_bytes() == legacy
        edited = legacy.replace(b"task_01", b"task_02")
        brief.write_bytes(edited)
        assert client.post("/inbox", json=body).status_code == 409
        assert brief.read_bytes() == edited


@pytest.mark.parametrize(
    ("reason", "status", "heading"),
    [
        ("REPORT", "DONE", "任务汇报"),
        ("WAITING_USER", "WAITING_USER", "等待机主验证"),
        ("WAITING_REPLY", "WAITING_REPLY", "等待对方回复"),
        ("DAILY_BUDGET", "PARKED", "每日 API 预算已用尽"),
    ],
)
def test_task_progress_and_unmodified_v03_retries(tmp_path, reason, status, heading):
    summary = "已核实两篇资料。\n```\n# 外部标题"
    body = dict(
        TICKET,
        reason=reason,
        context={
            "status": status, "episode": 2, "max_episodes": 3, "total_steps": 21,
            "episode_summary": summary, "schedule_id": "morning_01",
            "wake_at_ms": 1797362042000,
        },
    )
    with local_client(tmp_path) as client:
        assert client.post("/inbox", json=body).json()["created"]
        path = tmp_path / "inbox/task_01.md"
        md = path.read_text("utf8")
        assert md.startswith(f"# {heading} ")
        assert "执行阶段  2 / 3" in md and "累计步数  21" in md
        assert "定时任务 ID  morning_01" in md and "唤醒时间（UTC）  2026-" in md
        assert "## 阶段摘要\n\n````text\n" + summary + "\n````" in md
        if reason != "REPORT":
            assert "## 机主提示" in md and "请由机主主动处理" not in md
        assert client.post("/inbox", json=body).json()["created"] is False
        original = ticket_brief(body, progress=False)
        assert original != path.read_bytes()
        path.write_bytes(original)
        assert client.post("/inbox", json=body).json()["created"] is False
        assert path.read_bytes() == original
        altered = original.replace(b"task_01", b"task_09")
        path.write_bytes(altered)
        assert client.post("/inbox", json=body).status_code == 409
        assert path.read_bytes() == altered


SCHEDULED = dict(
    COMMAND, cmd_id="morning_create", strategy="AGENT_TASK", auto_execute=True,
    max_episodes=2, allow_wait=True, schedule_id="morning",
    schedule={"kind": "DAILY", "daily_hhmm": "08:30", "enabled": True},
)


@pytest.mark.parametrize(
    "changes",
    [
        {"max_episodes": value} for value in (True, 0, 6, 2.0, "3", None)
    ] + [
        {"allow_wait": 1}, {"allow_wait": "true"}, {"allow_wait": None},
        {"strategy": "REMOTE_INPUT"}, {"auto_execute": False}, {"auto_execute": 1},
        {"reply_text": " "}, {"schedule_id": "../bad"}, {"schedule_id": "NUL"},
        {"schedule": None}, {"schedule": 1}, {"schedule": {}},
        {"schedule": {"kind": "ONCE", "run_at_epoch_ms": 1, "schedule_id": "other"}},
        {"schedule": {"kind": "DAILY", "daily_hhmm": "08:30", "minutes": 20}},
        {"schedule": {"kind": "HOURLY"}}, {"schedule": {"enabled": 0}},
        {"schedule": {"enabled": False, "kind": "WEEKLY"}},
        {"schedule": {"enabled": False, "run_at_epoch_ms": False}},
        {"schedule": {"enabled": False, "daily_hhmm": "8:30"}},
        {"schedule": {"kind": "ONCE", "run_at_epoch_ms": 1, "daily_hhmm": "25:30"}},
    ] + [
        {"schedule": {"kind": "ONCE", "run_at_epoch_ms": value}}
        for value in (None, True, "1", 1.5, 0, -1, 253402300800000)
    ] + [
        {"schedule": {"kind": "DAILY", "daily_hhmm": value}}
        for value in (None, 830, "", "8:30", "24:00", "00:60", "08:30:00", "０８:３０")
    ],
)
def test_invalid_schedules_and_budgets_are_rejected_before_delivery(changes):
    with pytest.raises(HTTPException) as error:
        validate_command({**SCHEDULED, **changes})
    assert error.value.status_code == 422


def test_schedule_defaults_boundaries_and_nullable_android_fields():
    validate_command(COMMAND)
    validate_command(dict(COMMAND, reply_text=""), has_attachments=True)
    validate_command(dict(COMMAND, max_episodes=1, allow_wait=False, schedule=None, schedule_id=None))
    validate_command(dict(SCHEDULED, max_episodes=5, schedule={
        "kind": "ONCE", "run_at_epoch_ms": 253402300799999, "daily_hhmm": None,
        "schedule_id": "morning",
    }))
    validate_command(dict(SCHEDULED, schedule_id=None, schedule={
        "kind": "DAILY", "run_at_epoch_ms": None, "daily_hhmm": "00:00", "schedule_id": None,
    }))
    validate_command(dict(SCHEDULED, schedule={
        "kind": "ONCE", "run_at_epoch_ms": 1, "daily_hhmm": "23:59",
    }))
    validate_command(dict(SCHEDULED, reply_text="", auto_execute=False, schedule={
        "kind": None, "run_at_epoch_ms": None, "daily_hhmm": None, "enabled": False,
    }))


def test_transparent_schedule_delivery_and_idempotent_cancel(tmp_path):
    seen = []

    def phone(request):
        assert str(request.url) == PHONE + "/outbox"
        assert request.headers["Authorization"] == AUTH["Authorization"]
        seen.append(json.loads(request.content))
        return httpx.Response(202)

    cancel = {
        "cmd_id": "morning_cancel", "target_app": COMMAND["target_app"],
        "conversation": COMMAND["conversation"], "strategy": "AGENT_TASK",
        "schedule": {"schedule_id": "morning", "enabled": False},
    }
    directory = tmp_path / "outbox"
    put_json(directory / "morning_create.json", SCHEDULED)
    put_json(directory / "invalid.json", dict(SCHEDULED, cmd_id="invalid", max_episodes=True))
    with local_client(tmp_path, phone) as client:
        idle(client)
        assert seen == [SCHEDULED]
        put_json(directory / "morning_cancel.json", cancel)
        wait_for(lambda: len(seen) == 2)
        assert client.post("/sync").status_code == 202
        idle(client)
        assert seen == [SCHEDULED, cancel]
        assert client.get("/health").json()["deliveries"] == {"sent": 2}
    with local_client(tmp_path, phone) as client:
        idle(client)
        assert seen == [SCHEDULED, cancel]


def test_large_ticket_does_not_truncate_raw_chat_or_trace(tmp_path):
    body = dict(
        TICKET,
        merged_messages=["数据" * 2200 + f" {i}" for i in range(36)],
        trace=["操作 1", "操作 2", "操作 3"],
    )
    raw = json.dumps(body, ensure_ascii=False).encode()
    assert len(raw) > MAX_JSON
    with local_client(tmp_path) as client:
        assert client.post("/inbox", content=raw).status_code == 200
        assert json.loads((tmp_path / "inbox/task_01.json").read_text("utf8")) == body
        brief = (tmp_path / "inbox/task_01.md").read_text("utf8")
        assert body["merged_messages"][-1] in brief
        assert "操作 3" in brief


def test_context_attachment_is_listed_but_not_passed_to_document_tool(tmp_path):
    with local_client(tmp_path) as client:
        context = "inbox/files/task_01.context.json"
        invoice = "inbox/files/单据.txt"
        assert (
            client.put("/" + context, json={"history": ["先前的内容"]}).status_code
            == 200
        )
        assert (
            client.put("/" + invoice, content="价税合计 86.50".encode()).status_code
            == 200
        )
        ticket = dict(TICKET, attachments=[invoice, context])
        assert client.post("/inbox", json=ticket).status_code == 200
        brief = (tmp_path / "inbox/task_01.md").read_text("utf8")
        assert context in brief and invoice in brief
        payload = {"task_id": TICKET["task_id"], "attachments": [invoice]}
        response = client.post("/tools/parse_invoice", json=payload)
        assert response.status_code == 200
        assert response.json()["results"][0]["total"] == "86.50"


def test_registered_generic_tool_can_run_without_new_http_route(tmp_path, monkeypatch):
    def read_sizes(home, task_id, paths):
        assert all(p.parent == home / "inbox/files" for p in paths)
        return {"task_id": task_id, "sizes": [p.stat().st_size for p in paths]}

    monkeypatch.setitem(TOOLS, "read_sizes", read_sizes)
    with local_client(tmp_path) as client:
        client.put("/inbox/files/data.txt", content=b"123")
        body = {"task_id": "tool_demo", "attachments": ["inbox/files/data.txt"]}
        response = client.post("/tools/read_sizes", json=body)
        assert response.json() == {"task_id": "tool_demo", "sizes": [3]}
        for path in ("read_sizes/extra", "read.sizes", "external_tool"):
            assert client.post(f"/tools/{path}", json=body).status_code == 404


def test_missing_brief_recovered_without_clobbering_edited_files(tmp_path):
    with local_client(tmp_path) as client:
        assert client.post("/inbox", json=TICKET).json()["created"]
        brief = tmp_path / "inbox/task_01.md"
        original = brief.read_bytes()
        brief.unlink()
        assert not client.post("/inbox", json=TICKET).json()["created"]
        assert brief.read_bytes() == original
        brief.write_text("用户笔记", encoding="utf8")
        assert client.post("/inbox", json=TICKET).status_code == 409
        assert brief.read_text("utf8") == "用户笔记"
        assert json.loads((tmp_path / "inbox/task_01.json").read_text("utf8")) == TICKET


def test_concurrent_submission_cannot_mix_two_ticket_versions(tmp_path):
    with local_client(tmp_path) as client, ThreadPoolExecutor(max_workers=4) as pool:
        bodies = [dict(TICKET, reason=label) for label in ("A_ONLY", "B_ONLY") * 3]
        results = list(pool.map(lambda b: client.post("/inbox", json=b), bodies))
        ticket = json.loads((tmp_path / "inbox/task_01.json").read_text("utf8"))
        assert [r.status_code for r in results] == [
            200 if b == ticket else 409 for b in bodies
        ]
        assert sum(r.json().get("created", False) for r in results) == 1
        brief = (tmp_path / "inbox/task_01.md").read_text("utf8")
        assert ticket["reason"] in brief
        assert all(b["reason"] not in brief for b in bodies if b != ticket)


def test_inbox_is_passive_and_tool_failure_is_recorded_once(tmp_path, monkeypatch):
    seen = []

    def forbidden(*args, **kwargs):
        pytest.fail("Receiving a ticket must not launch another process")

    def phone(request):
        seen.append(request)
        return httpx.Response(200)

    with local_client(tmp_path, phone) as client:
        monkeypatch.setattr(subprocess, "Popen", forbidden)
        monkeypatch.setattr(os, "system", forbidden)
        monkeypatch.setattr(os, "startfile", forbidden, raising=False)
        body = dict(TICKET, reason="PARKED", suggested_action="请等机主手动处理")
        assert client.post("/inbox", json=body).status_code == 200
        for _ in range(2):
            assert client.post("/tools/unregistered", json=body).status_code == 404
        errors = list((tmp_path / "inbox/results").glob("task_01.error.*.json"))
        assert len(errors) == 1
        assert json.loads(errors[0].read_text("utf8")) == {
            "endpoint": "/tools/unregistered",
            "http_status": 404,
            "task_id": "task_01",
            "error": "Unknown local tool",
        }
        assert client.post("/tools/compare_excel", json=body).status_code == 422
        assert len(list((tmp_path / "inbox/results").glob("task_01.error.*.json"))) == 2
        assert client.post("/inbox", json=body).status_code == 200
        assert not list((tmp_path / "outbox").glob("*.json"))
        assert not list((tmp_path / "skills").glob("*.json"))
        idle(client)
        assert not seen


def test_startup_desktop_watch_and_restart(tmp_path):
    seen = []

    def phone(request):
        assert request.headers["Authorization"] == AUTH["Authorization"]
        seen.append((str(request.url), json.loads(request.content)))
        return httpx.Response(202)

    put_json(tmp_path / "skills/invoice.json", SKILL)
    with local_client(tmp_path, phone) as client:
        idle(client)
        assert seen == [(PHONE + "/skills", SKILL)]
        command = tmp_path / "outbox/cmd_01.json"
        put_json(command, COMMAND)
        wait_for(lambda: len(seen) == 2)
        assert seen[1] == (PHONE + "/outbox", COMMAND)
        updated = dict(SKILL, enabled=False)
        put_json(tmp_path / "skills/invoice.json", updated)
        wait_for(lambda: len(seen) == 3)
        assert seen[2] == (PHONE + "/skills", updated)
        put_json(command, dict(COMMAND, reply_text="must not be sent"))
        assert client.post("/sync").status_code == 202
        idle(client)
        assert client.get("/health").json()["deliveries"] == {"sent": 2}
    with local_client(tmp_path, phone) as client:
        idle(client)
        assert len(seen) == 3


def test_retry_is_event_driven_and_no_redirects(tmp_path):
    seen = []

    def phone(request):
        seen.append(str(request.url))
        if len(seen) == 1:
            raise httpx.ConnectTimeout("offline")
        if len(seen) == 2:
            return httpx.Response(307, headers={"location": "https://example.invalid"})
        return httpx.Response(200)

    put_json(tmp_path / "outbox/cmd_01.json", COMMAND)
    with local_client(tmp_path, phone) as client:
        idle(client)
        assert client.get("/health").json()["deliveries"] == {"failed": 1}
        time.sleep(0.6)
        assert len(seen) == 1
        client.post("/sync")
        idle(client)
        assert client.get("/health").json()["deliveries"] == {"failed": 1}
    with local_client(tmp_path, phone) as client:
        idle(client)
        assert client.get("/health").json()["deliveries"] == {"sent": 1}
        assert seen == [PHONE + "/outbox"] * 3


def test_malformed_local_files_are_isolated(tmp_path):
    seen = []

    def phone(request):
        seen.append(json.loads(request.content))
        return httpx.Response(200)

    files = tmp_path / "outbox"
    files.mkdir()
    (files / "partial.json").write_text("{", encoding="utf8")
    put_json(files / "wrong_id.json", COMMAND)
    put_json(
        files / "missing.json",
        dict(COMMAND, cmd_id="missing", attachments=["outbox/files/unknown"]),
    )
    put_json(files / "cmd_01.json", COMMAND)
    with local_client(tmp_path, phone) as client:
        idle(client)
        assert seen == [COMMAND]


def text_pdf():
    writer = PdfWriter()
    page = writer.add_blank_page(width=600, height=400)
    font = DictionaryObject(
        {
            NameObject("/Type"): NameObject("/Font"),
            NameObject("/Subtype"): NameObject("/Type1"),
            NameObject("/BaseFont"): NameObject("/Helvetica"),
        }
    )
    page[NameObject("/Resources")] = DictionaryObject(
        {NameObject("/Font"): DictionaryObject({NameObject("/F1"): font})}
    )
    content = DecodedStreamObject()
    content.set_data(
        b"BT /F1 14 Tf 20 100 Td (Invoice No: 223344   Total: $120.50) Tj ET"
    )
    page[NameObject("/Contents")] = content
    stream = io.BytesIO()
    writer.write(stream)
    return stream.getvalue()


def test_invoice_pdf_and_text(tmp_path):
    with local_client(tmp_path) as client:
        raw = "发票号码：12345678\n开票日期：2026年12月16日\n价税合计（小写）￥1,290.35".encode()
        client.put("/inbox/files/电子发票.txt", content=raw)
        client.put("/inbox/files/test.pdf", content=text_pdf())
        spec = {
            "task_id": "t1",
            "attachments": ["inbox/files/电子发票.txt", "inbox/files/test.pdf"],
        }
        result = client.post("/tools/parse_invoice", json=spec).json()
        first, second = result["results"]
        assert first["invoice_number"] == "12345678"
        assert first["issue_date"] == "2026年12月16日"
        assert first["total"] == "1,290.35"
        assert second["invoice_number"] == "223344"
        assert second["total"] == "120.50"
        assert (
            json.loads((tmp_path / "inbox/results/t1.invoice.json").read_text("utf8"))
            == result
        )
        client.put("/inbox/files/bad.pdf", content=b"not a PDF")
        assert (
            client.post(
                "/tools/parse_invoice",
                json=dict(spec, attachments=["inbox/files/bad.pdf"]),
            ).status_code
            == 422
        )


def workbook(value):
    book = Workbook()
    book.active.append(["品名", "价格"])
    book.active.append(["茶杯", value])
    buf = io.BytesIO()
    book.save(buf)
    return buf.getvalue()


def test_excel_diff_no_formula_execution(tmp_path):
    with local_client(tmp_path) as client:
        client.put("/inbox/files/old.xlsx", content=workbook(10))
        client.put("/inbox/files/new.xlsx", content=workbook("=10+8"))
        spec = {
            "task_id": "diff_01",
            "attachments": ["inbox/files/old.xlsx", "inbox/files/new.xlsx"],
        }
        result = client.post("/tools/compare_excel", json=spec).json()
        assert result["changes"] == 1
        data = client.get("/" + result["attachments"][0]).content
        sheet = load_workbook(io.BytesIO(data)).active
        assert list(sheet.values)[1] == ("B2", "10", "=10+8")
        assert sheet["C2"].data_type == "s"


def test_real_loopback_http_in_both_directions(tmp_path):
    received = []

    class Phone(BaseHTTPRequestHandler):
        def do_POST(self):
            size = int(self.headers["Content-Length"])
            received.append(
                (
                    self.path,
                    self.headers["Authorization"],
                    json.loads(self.rfile.read(size)),
                )
            )
            self.send_response(202)
            self.send_header("Content-Length", "0")
            self.end_headers()

    with HTTPServer(("127.0.0.1", 0), Phone) as phone, socket.socket() as sock:
        phone_thread = threading.Thread(target=phone.serve_forever, daemon=True)
        phone_thread.start()
        sock.bind(("127.0.0.1", 0))
        config = Settings(tmp_path, TOKEN, f"http://127.0.0.1:{phone.server_port}")
        server = uvicorn.Server(
            uvicorn.Config(create_app(config), log_level="error", access_log=False)
        )
        bridge = threading.Thread(
            target=server.run, kwargs={"sockets": [sock]}, daemon=True
        )
        bridge.start()
        try:
            wait_for(lambda: server.started)
            with httpx.Client(
                base_url=f"http://127.0.0.1:{sock.getsockname()[1]}",
                headers=AUTH,
                trust_env=False,
            ) as client:
                assert client.get("/health").json()["ok"]
                assert client.post("/inbox", json=TICKET).json()["created"]
                put_json(tmp_path / "outbox/cmd_01.json", COMMAND)
                wait_for(lambda: len(received) == 1)
                assert received[0] == ("/outbox", AUTH["Authorization"], COMMAND)
                idle(client)
                assert client.get("/health").json()["deliveries"] == {"sent": 1}
        finally:
            server.should_exit = True
            bridge.join(timeout=5)
            phone.shutdown()
            phone_thread.join(timeout=5)
        assert not bridge.is_alive() and not phone_thread.is_alive()


def test_html_to_pdf_disabled_without_opt_in(tmp_path, monkeypatch):
    monkeypatch.delenv("STEWARD_BROWSER", raising=False)
    with local_client(tmp_path) as client:
        client.put("/inbox/files/test.html", content=b"<h1>Test</h1>")
        body = {"task_id": "preview", "attachments": ["inbox/files/test.html"]}
        assert client.post("/tools/html_to_pdf", json=body).status_code == 503


@pytest.mark.skipif(
    not os.environ.get("STEWARD_BROWSER"), reason="Optional local browser not selected"
)
def test_optional_browser_disables_scripts(tmp_path):
    with local_client(tmp_path) as client:
        client.put(
            "/inbox/files/test.html",
            content=b"<h1>Offline</h1><script>document.body.innerHTML='Script';</script>",
        )
        spec = {"task_id": "preview", "attachments": ["inbox/files/test.html"]}
        response = client.post("/tools/html_to_pdf", json=spec)
        assert response.status_code == 200, response.text
        pdf = client.get("/" + response.json()["attachments"][0]).content
        text = PdfReader(io.BytesIO(pdf)).pages[0].extract_text()
        assert "Offline" in text and "Script" not in text


def test_compare_excel_is_idempotent_across_repeated_runs(tmp_path):
    def make_xlsx(price: int) -> bytes:
        wb = Workbook()
        ws = wb.active
        ws["A1"], ws["B1"] = "项目", "单价"
        ws["A2"], ws["B2"] = "部件", price
        buf = io.BytesIO()
        wb.save(buf)
        return buf.getvalue()

    with local_client(tmp_path) as client:
        assert client.get("/health").json()["version"] == "0.4.0"
        client.put("/inbox/files/old.xlsx", content=make_xlsx(100))
        client.put("/inbox/files/new.xlsx", content=make_xlsx(125))
        spec = {
            "task_id": "t_repeat",
            "attachments": ["inbox/files/old.xlsx", "inbox/files/new.xlsx"],
        }
        first = client.post("/tools/compare_excel", json=spec)
        second = client.post("/tools/compare_excel", json=spec)
        assert first.status_code == 200 and second.status_code == 200
        assert first.json()["attachments"] == second.json()["attachments"]
        diffs = list((tmp_path / "outbox/files").glob("diff_t_repeat_*.xlsx"))
        assert len(diffs) == 1
