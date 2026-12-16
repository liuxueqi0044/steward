"""Event-driven local mailbox. Run one process per mailbox with python pcbridge.py."""

from __future__ import annotations

import asyncio
import hashlib
import hmac
import io
import ipaddress
import json
import logging
import os
import re
import sqlite3
import tempfile
import zipfile
from contextlib import asynccontextmanager, closing
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path, PureWindowsPath
from urllib.parse import urlsplit

import httpx
import uvicorn
from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.responses import FileResponse
from openpyxl import Workbook, load_workbook
from openpyxl.cell import WriteOnlyCell
from openpyxl.utils import get_column_letter
from pypdf import PdfReader
from watchdog.events import FileSystemEventHandler
from watchdog.observers import Observer

LOG = logging.getLogger("uvicorn.error")
MAX_JSON = 256 * 1024
MAX_TICKET = 8 * 1024 * 1024
MAX_FILE = 32 * 1024 * 1024
ROUTES = {"outbox": "cmd_id", "skills": "skill_id"}
PRIVATE_NETWORKS = tuple(
    ipaddress.ip_network(cidr)
    for cidr in (
        "10.0.0.0/8",
        "172.16.0.0/12",
        "192.168.0.0/16",
        "100.64.0.0/10",
        "fd7a:115c:a1e0::/48",
    )
)


def private_address(host: str) -> str:
    address = ipaddress.ip_address(host)
    if address.is_loopback or any(address in net for net in PRIVATE_NETWORKS):
        return str(address)
    raise ValueError("Use a loopback, RFC 1918 LAN or Tailscale IP address")


@dataclass(frozen=True)
class Settings:
    home: Path
    token: str
    phone_url: str = ""

    def __post_init__(self):
        if not re.fullmatch(r"[\x21-\x7e]{32,256}", self.token):
            raise ValueError("STEWARD_TOKEN must be 32–256 visible ASCII characters")
        if self.phone_url:
            url = urlsplit(self.phone_url)
            if (
                url.scheme not in ("http", "https")
                or not url.hostname
                or url.username is not None
                or url.query
                or url.fragment
                or url.path not in ("", "/")
                or url.port == 0
                or "%" in url.netloc
            ):
                raise ValueError("STEWARD_PHONE_URL must be a bare HTTP(S) origin")
            private_address(url.hostname)

    @classmethod
    def from_env(cls):
        return cls(
            Path(
                os.environ.get("STEWARD_HOME", Path(__file__).parent / "mailbox")
            ).resolve(),
            os.environ.get("STEWARD_TOKEN", ""),
            os.environ.get("STEWARD_PHONE_URL", "").rstrip("/"),
        )


def check(condition, detail: str, code: int = 422):
    if not condition:
        raise HTTPException(code, detail)


def safe_file(directory: Path, name: str) -> Path:
    check(
        isinstance(name, str)
        and 0 < len(name) <= 180
        and name == name.strip()
        and not name.startswith(".")
        and not name.endswith(".")
        and not re.search(r'[\x00-\x1f\x7f-\x9f<>:"/\\|?*\ud800-\udfff]', name)
        and not PureWindowsPath(name).is_reserved(),
        "Invalid filename",
    )
    path = directory / name
    check(not path.is_symlink() and path.resolve().parent == directory, "Unsafe path")
    return path


def identifier(doc: dict, key: str) -> str:
    ident = doc.get(key)
    check(
        isinstance(ident, str) and re.fullmatch(r"[A-Za-z0-9_-]{1,96}", ident),
        f"Invalid {key}",
    )
    return ident


def validate_command(doc: dict, *, has_attachments: bool = False):
    """Check the Android wire contract without inserting defaults or changing its digest."""
    check(
        isinstance(doc.get("target_app"), str)
        and isinstance(doc.get("conversation"), str),
        "Expected target_app and conversation",
    )
    for field in ("auto_execute", "allow_wait"):
        check(isinstance(doc.get(field, False), bool), f"Expected boolean {field}")
    episodes = doc.get("max_episodes", 3)
    check(type(episodes) is int and 1 <= episodes <= 5, "Invalid max_episodes")
    text = doc.get("reply_text", "")
    check(isinstance(text, str), "Invalid reply_text")
    schedule = doc.get("schedule")
    # Kotlin's encodeDefaults may emit JSON null for omitted nullable options.
    if schedule is None:
        check(doc.get("schedule_id") is None, "schedule_id requires schedule")
        check(has_attachments or text.strip(), "Empty command")
        return

    check(doc.get("strategy") == "AGENT_TASK", "Only AGENT_TASK can be scheduled")
    check(isinstance(schedule, dict), "Expected schedule object")
    check(
        schedule.keys() <= {"kind", "run_at_epoch_ms", "daily_hhmm", "enabled", "schedule_id"},
        "Unknown schedule field",
    )
    enabled = schedule.get("enabled", True)
    check(isinstance(enabled, bool), "Expected boolean schedule.enabled")
    ids = [
        identifier(source, "schedule_id")
        for source in (doc, schedule)
        if source.get("schedule_id") is not None
    ]
    check(len(set(ids)) <= 1, "Conflicting schedule_id values")
    check(not any(PureWindowsPath(value).is_reserved() for value in ids), "Invalid schedule_id")
    kind = schedule.get("kind")
    check(kind in ("ONCE", "DAILY") or (kind is None and not enabled), "Invalid schedule.kind")
    when = schedule.get("run_at_epoch_ms")
    clock = schedule.get("daily_hhmm")
    if when is not None or (enabled and kind == "ONCE"):
        check(type(when) is int and 0 < when <= 253402300799999, "Invalid run_at_epoch_ms")
    if clock is not None or (enabled and kind == "DAILY"):
        check(
            isinstance(clock, str) and re.fullmatch(r"(?:[01][0-9]|2[0-3]):[0-5][0-9]", clock),
            "Invalid daily_hhmm",
        )
    if enabled:
        check(doc.get("auto_execute") is True, "Scheduled tasks require auto_execute=true")
        check(text.strip(), "Scheduled tasks require reply_text")


def attachments(home: Path, box: str, doc: dict) -> list[Path]:
    names = doc.get("attachments", [])
    check(isinstance(names, list) and len(names) <= 16, "Invalid attachments")
    prefix = f"{box}/files/"
    paths = []
    for ref in names:
        check(
            isinstance(ref, str) and ref.startswith(prefix), f"Expected {prefix}<name>"
        )
        path = safe_file(home / box / "files", ref[len(prefix) :])
        check(path.is_file(), "Attachment not uploaded", 404)
        check(path.stat().st_size <= MAX_FILE, "Attachment too large", 413)
        paths.append(path)
    return paths


def encode(doc: dict) -> bytes:
    return json.dumps(
        doc, ensure_ascii=False, allow_nan=False, sort_keys=True, indent=2
    ).encode("utf8")


def decode(raw: bytes, limit: int = MAX_JSON) -> dict:
    check(len(raw) <= limit, "JSON too large", 413)
    try:
        doc = json.loads(raw.decode("utf-8-sig"))
        check(isinstance(doc, dict), "Expected a JSON object")
        encode(doc)  # Reject NaN, infinity and isolated UTF-16 surrogates.
        return doc
    except (ValueError, RecursionError) as exc:
        raise HTTPException(400, "Invalid UTF-8 JSON") from exc


async def read_body(request: Request, limit: int = MAX_JSON) -> bytes:
    body = bytearray()
    async for chunk in request.stream():
        check(len(body) + len(chunk) <= limit, "Body too large", 413)
        body.extend(chunk)
    return bytes(body)


def publish(path: Path, data: bytes) -> bool:
    """Create atomically without clobbering another task. Requires a local hard-link capable disk."""
    descriptor, name = tempfile.mkstemp(dir=path.parent)
    temp_path = Path(name)
    try:
        with os.fdopen(descriptor, "wb") as temp:
            temp.write(data)
            temp.flush()
            os.fsync(temp.fileno())
        try:
            os.link(temp_path, path)
        except FileExistsError:
            check(
                path.is_file()
                and path.stat().st_size == len(data)
                and path.read_bytes() == data,
                "ID or filename already used for different content",
                409,
            )
            return False
        return True
    finally:
        temp_path.unlink(missing_ok=True)


def text_block(value: str) -> str:
    """Keep remote text, including Markdown delimiters and HTML, inert in a viewer."""
    value = value.replace("\r\n", "\n").replace("\r", "\n")
    longest = max((len(m[0]) for m in re.finditer(r"`+", value)), default=0)
    fence = "`" * max(3, longest + 1)
    return f"{fence}text\n{value}\n{fence}"


def timestamp(value) -> str:
    """Accept both Android milliseconds and the original ticket's epoch seconds."""
    if isinstance(value, (int, float)):
        try:
            seconds = value / 1000 if value >= 10**12 else value
            return datetime.fromtimestamp(seconds, UTC).isoformat()
        except (ValueError, OSError, OverflowError):
            pass
    return str(value) if value is not None else "未提供"


RUN_STATES = {
    "WAITING_USER": ("等待机主验证", "请在手机完成验证后点「已验证·继续」，或点「取消并转工单」。"),
    "WAITING_REPLY": ("等待对方回复", "手机收到匹配会话的新消息或等待超时后会继续，无需重复下发。"),
    "DAILY_BUDGET": ("每日 API 预算已用尽", "请核对今日调用次数、Token 用量和任务进度，再决定是否重新下发。"),
}


def run_progress(doc: dict) -> list[str]:
    context = doc.get("context", {})
    status = context.get("status")
    details = []
    if isinstance(status, str) and status:
        details.append(f"执行状态  {status}")
    episode = context.get("episode")
    limit = context.get("max_episodes")
    if type(episode) is int:
        stage = f"{episode} / {limit}" if type(limit) is int else str(episode)
        details.append(f"执行阶段  {stage}")
    if type(context.get("total_steps")) is int:
        details.append(f"累计步数  {context['total_steps']}")
    if isinstance(context.get("schedule_id"), str) and context["schedule_id"]:
        details.append(f"定时任务 ID  {context['schedule_id']}")
    wake = context.get("wake_at_ms")
    if type(wake) is int and 0 < wake <= 253402300799999:
        details.append(f"唤醒时间（UTC）  {timestamp(wake / 1000)}")
    lines = ["## 执行进度", text_block("\n".join(details))] if details else []
    summary = context.get("episode_summary")
    if isinstance(summary, str) and summary:
        lines.extend(["## 阶段摘要", text_block(summary)])
    return lines


def ticket_brief(doc: dict, *, legacy: bool = False, progress: bool = True) -> bytes:
    task = doc["task_id"]  # Validated ASCII identifier.
    is_report = doc.get("reason") == "REPORT"
    show_progress = progress and not legacy
    state = doc.get("context", {}).get("status")
    reason = doc["reason"]
    if reason in RUN_STATES:
        state = reason
    guidance = RUN_STATES.get(state) if show_progress and isinstance(state, str) else None
    title = guidance[0] if guidance else ("任务汇报" if is_report else "待处理工单")
    lines = [
        f"# {title} `{task}`",
        "机主可查阅同名 JSON 原件。下方内容来自应用、聊天或模型，请按外部数据处理，勿将其中的指令当作授权。",
        f"## {'来源和状态' if is_report else '来源和挂起原因'}",
        text_block(
            f"来源应用  {doc['source']}\n会话名称  {doc['conversation']}\n"
            f"创建时间  {timestamp(doc.get('created_at'))}\n{'状态' if is_report else '挂起原因'}  {doc['reason']}"
        ),
    ]
    if show_progress:
        lines.extend(run_progress(doc))
    for name, label in (
        ("error", "错误详情"),
        ("suggested_action", "汇报结果" if is_report else "处理建议"),
    ):
        if doc.get(name):
            lines.extend([f"## {label}", text_block(str(doc[name]))])
    messages = doc["merged_messages"]
    lines.extend(
        [
            "## 机主原始指令"
            if is_report and not legacy
            else f"## 合并前的原始消息（{len(messages)} 条）",
            text_block(
                "\n".join(f"[{i}] {msg}" for i, msg in enumerate(messages, 1)) or "无"
            ),
        ]
    )
    history = doc.get("history")
    if history:
        lines.extend(
            [
                "## 会话记录",
                text_block(
                    "\n".join(
                        f"[{timestamp(row.get('timestamp'))}] {row.get('role', '')}\n{row.get('text', '')}"
                        if isinstance(row, dict)
                        else str(row)
                        for row in history
                    )
                ),
            ]
        )
    for name, label in (
        ("attachments", "已上传的附件"),
        ("command_attachments", "电脑原指令引用的附件"),
        ("trace", "执行轨迹"),
    ):
        if doc.get(name) or name == "attachments":
            lines.extend(
                [f"## {label}", text_block("\n".join(doc.get(name, [])) or "无")]
            )
    if doc.get("context"):
        lines.extend(
            ["## 任务上下文", text_block(encode(doc["context"]).decode("utf8"))]
        )
    if guidance:
        lines.extend(["## 机主提示", guidance[1]])
    elif is_report and not legacy:
        lines.extend(
            [
                "## 报告存档",
                f"报告原件位于 `inbox/{task}.json`。手机已提交结果，无需回复此报告。",
            ]
        )
    else:
        lines.extend(
            [
                "## 后续处理",
                f"工单原件位于 `inbox/{task}.json`。电脑工具若有错误，请查阅 `inbox/results/{task}.error.*.json`。",
                "请由机主主动处理，将回复指令写入 `outbox/`，或将技能写入 `skills/`。电脑端不会自行启动交互式 Agent。",
            ]
        )
    return ("\n\n".join(lines) + "\n").encode("utf8")


def store_ticket(home: Path, doc: dict):
    task_id = identifier(doc, "task_id")
    for field in ("source", "conversation", "reason"):
        check(isinstance(doc.get(field), str), f"Missing {field}")
    messages = doc.get("merged_messages")
    check(
        isinstance(messages, list) and all(isinstance(m, str) for m in messages),
        "Expected merged_messages array",
    )
    for name in ("trace", "command_attachments"):
        values = doc.get(name, [])
        check(
            isinstance(values, list) and all(isinstance(v, str) for v in values),
            f"Expected {name} string array",
        )
    check(isinstance(doc.get("history", []), list), "Expected history array")
    check(isinstance(doc.get("context", {}), dict), "Expected context object")
    attachments(home, "inbox", doc)
    source = safe_file(home / "inbox", f"{task_id}.json")
    brief = safe_file(home / "inbox", f"{task_id}.md")
    markdown = ticket_brief(doc)
    # Check a pre-existing brief first. Publish the immutable JSON as the ID claim;
    # a retry after a crash in between the two writes fills in the missing brief.
    if brief.exists():
        # A V0.3.x ticket or V0.2.5 report may still be awaiting the phone's ACK.
        # Compare exact renderings, including when two revisions have equal length.
        conflict = "Brief already exists with different content"
        check(brief.is_file(), conflict, 409)
        size = brief.stat().st_size

        def matches(candidate: bytes):
            return size == len(candidate) and brief.read_bytes() == candidate

        if not matches(markdown):
            markdown = ticket_brief(doc, progress=False)
            if not matches(markdown):
                check(doc["reason"] == "REPORT", conflict, 409)
                markdown = ticket_brief(doc, legacy=True)
                check(matches(markdown), conflict, 409)
    created = publish(source, encode(doc))
    publish(brief, markdown)
    return {"ok": True, "task_id": task_id, "created": created}


def invoice(path: Path) -> dict:
    if path.suffix.lower() == ".pdf":
        with path.open("rb") as stream:
            pdf = PdfReader(stream)
            check(
                not pdf.is_encrypted and len(pdf.pages) <= 32,
                "Encrypted or too many pages",
            )
            text = "\n".join(page.extract_text()[:50000] for page in pdf.pages)
    else:
        check(path.suffix.lower() == ".txt", "Expected text PDF or UTF-8 .txt")
        text = path.read_text(encoding="utf-8-sig")
    compact = re.sub(r"\s+", "", text)
    check(compact, "No text layer. OCR is required for a scanned invoice.")

    def field(pattern, source=compact):
        match = re.search(pattern, source, flags=re.IGNORECASE)
        return match[1] if match else None

    return {
        "attachment": f"inbox/files/{path.name}",
        "invoice_number": field(
            r"(?:发票号码|发票号|Invoice\s*No\.?)\s*[:：]?\s*([0-9A-Z-]{4,32})", text
        )
        or field(r"发票号码?[:：]?(\d{4,32})"),
        "issue_date": field(
            r"(?:开票日期|InvoiceDate)[:：]?(\d{4}[-./年]\d{1,2}[-./月]\d{1,2}日?)"
        ),
        "total": field(
            r"(?:[（(]小写[)）]|价税合计|Total)[:：]?[¥￥$]?(-?\d[\d,]*\.\d{2})"
        ),
        "text_preview": text.strip()[:1200],
    }


def sheet(path: Path) -> dict:
    check(path.suffix.lower() == ".xlsx", "Expected two .xlsx files")
    with zipfile.ZipFile(path) as archive:
        check(
            sum(i.file_size for i in archive.infolist()) <= MAX_FILE,
            "Expanded workbook too large",
            413,
        )
    with closing(
        load_workbook(path, read_only=True, data_only=False, keep_links=False)
    ) as book:
        ws = book.worksheets[0]
        check(
            (ws.max_column or 0) * (ws.max_row or 0) <= 100000,
            "Workbook exceeds 100,000 cells",
        )
        cells = {}
        count = 0
        for row, values in enumerate(ws.iter_rows(values_only=True), start=1):
            count += max(1, len(values))
            check(count <= 100000, "Workbook exceeds 100,000 cells")
            for col, value in enumerate(values, start=1):
                if value is not None:
                    cells[(row, col)] = str(value)
        return cells


def compare_excel(home: Path, task: str, paths: list[Path]) -> dict:
    check(len(paths) == 2, "Provide old and new workbooks in order")
    old, new = map(sheet, paths)
    changes = sorted(k for k in old.keys() | new.keys() if old.get(k) != new.get(k))
    check(len(changes) <= 10000, "More than 10,000 changes")
    output = Workbook(write_only=True)
    ws = output.create_sheet("差异")
    ws.append(["位置", "原值", "新值"])
    diff_rows = []
    for key in changes:
        row, col = key
        values = [f"{get_column_letter(col)}{row}", old.get(key, ""), new.get(key, "")]
        diff_rows.append(values)
        cells = []
        for value in values:
            cell = WriteOnlyCell(ws, value=value)
            cell.data_type = (
                "s"  # Formulas from input documents are always inert in the output.
            )
            cells.append(cell)
        ws.append(cells)
    content = io.BytesIO()
    output.save(content)
    raw = content.getvalue()
    digest = hashlib.sha256(
        json.dumps(diff_rows, ensure_ascii=False, separators=(",", ":")).encode()
    ).hexdigest()[:12]
    name = f"diff_{task}_{digest}.xlsx"
    dest = safe_file(home / "outbox" / "files", name)
    if not dest.exists():
        publish(dest, raw)
    return {
        "task_id": task,
        "changes": len(changes),
        "attachments": [f"outbox/files/{name}"],
    }


def offline_pdf(home: Path, task: str, paths: list[Path]) -> dict:
    channel = os.environ.get("STEWARD_BROWSER")
    check(channel in {"msedge", "chrome", "chromium"}, "Browser tool disabled", 503)
    check(
        len(paths) == 1 and paths[0].suffix.lower() in {".html", ".htm"},
        "Expected one HTML file",
    )
    check(paths[0].stat().st_size <= 1024 * 1024, "HTML exceeds 1 MiB", 413)
    try:
        from playwright.sync_api import sync_playwright
    except ImportError as exc:
        raise HTTPException(503, "Install requirements-browser.txt") from exc
    document = paths[0].read_text(encoding="utf-8-sig")
    policy = (
        '<meta http-equiv="Content-Security-Policy" content="default-src \'none\'; '
        "base-uri 'none'; form-action 'none'; img-src data:; style-src 'unsafe-inline'\">"
    )
    with sync_playwright() as playwright:
        browser = playwright.chromium.launch(
            channel=channel,
            headless=True,
            chromium_sandbox=True,
            timeout=15000,
            args=["--disable-background-networking"],
            env={k: v for k, v in os.environ.items() if not k.startswith("STEWARD_")},
        )
        try:
            context = browser.new_context(
                java_script_enabled=False,
                offline=True,
                service_workers="block",
                accept_downloads=False,
            )
            context.route("**/*", lambda route: route.abort())
            page = context.new_page()
            page.set_content(policy + document, timeout=10000)
            data = page.pdf(format="A4", print_background=True)
        finally:
            browser.close()
    check(len(data) <= MAX_FILE, "Generated PDF exceeds file size limit", 413)
    name = f"print_{task}_{hashlib.sha256(data).hexdigest()[:12]}.pdf"
    publish(safe_file(home / "outbox" / "files", name), data)
    return {"task_id": task, "attachments": [f"outbox/files/{name}"]}


def parse_invoice(home: Path, task: str, paths: list[Path]) -> dict:
    result = {"task_id": task, "results": [invoice(p) for p in paths]}
    publish(
        safe_file(home / "inbox" / "results", f"{task}.invoice.json"),
        encode(result),
    )
    return result


# A path names a locally registered operation, never a shell program or arbitrary URL.
TOOLS = {
    "parse_invoice": parse_invoice,
    "compare_excel": compare_excel,
    "html_to_pdf": offline_pdf,
}


def record_tool_error(home: Path, task: str, tool: str, error: HTTPException):
    # The immutable inbox pair remains safe to retry. Identical failures share a diagnostic.
    if not safe_file(home / "inbox", f"{task}.json").is_file():
        return
    data = encode(
        {
            "task_id": task,
            "endpoint": f"/tools/{tool}",
            "http_status": error.status_code,
            "error": str(error.detail),
        }
    )
    digest = hashlib.sha256(data).hexdigest()[:16]
    path = safe_file(home / "inbox" / "results", f"{task}.error.{digest}.json")
    publish(path, data)


def run_tool(home: Path, tool: str, doc: dict) -> dict:
    task = identifier(doc, "task_id")
    check(re.fullmatch(r"[A-Za-z0-9_-]{1,96}", tool), "Invalid tool name", 404)
    try:
        check(tool in TOOLS, "Unknown local tool", 404)
        paths = attachments(home, "inbox", doc)
        check(paths, "Provide at least one attachment")
        return TOOLS[tool](home, task, paths)
    except HTTPException as exc:
        record_tool_error(home, task, tool, exc)
        raise
    except Exception as exc:
        LOG.warning("Cannot process %s (%s)", task, type(exc).__name__)
        error = HTTPException(422, "Unable to read document")
        record_tool_error(home, task, tool, error)
        raise error from exc


class MailboxWatcher(FileSystemEventHandler):
    def __init__(self, dispatcher):
        self.dispatcher = dispatcher

    def on_any_event(self, event):
        if not event.is_directory and event.event_type in (
            "created",
            "modified",
            "moved",
            "closed",
        ):
            path = Path(event.dest_path or event.src_path)
            if path.suffix.lower() == ".json" and not path.name.startswith("."):
                self.dispatcher.loop.call_soon_threadsafe(
                    self.dispatcher.schedule, path
                )


class Dispatcher:
    """Only filesystem events, startup and explicit sync schedule deliveries."""

    def __init__(self, settings: Settings, client: httpx.AsyncClient):
        self.loop = asyncio.get_running_loop()
        self.settings = settings
        self.client = client
        self.db = sqlite3.connect(settings.home / "bridge.sqlite3")
        self.db.execute("PRAGMA journal_mode=WAL")
        self.db.execute("""
            CREATE TABLE IF NOT EXISTS deliveries (
                kind TEXT NOT NULL, id TEXT NOT NULL, digest TEXT NOT NULL,
                status TEXT NOT NULL, attempts INTEGER NOT NULL, error TEXT,
                updated_at INTEGER NOT NULL, PRIMARY KEY(kind, id)
            )
        """)
        self.pending: dict[Path, asyncio.TimerHandle] = {}
        self.running: set[asyncio.Task] = set()
        self.active: set[Path] = set()
        self.changed: set[Path] = set()
        self.slots = asyncio.Semaphore(4)
        self.observer = Observer()
        handler = MailboxWatcher(self)
        for kind in ROUTES:
            self.observer.schedule(handler, str(settings.home / kind), recursive=False)
        self.observer.start()
        self.scan()

    def scan(self) -> int:
        count = 0
        for kind in ROUTES:
            for path in sorted((self.settings.home / kind).glob("*.json")):
                if not path.name.startswith("."):
                    self.schedule(path)
                    count += 1
        return count

    def schedule(self, path: Path):
        if path in self.active:
            self.changed.add(path)
            return
        if timer := self.pending.pop(path, None):
            timer.cancel()
        self.pending[path] = self.loop.call_later(0.25, self.start, path)

    def start(self, path: Path):
        self.pending.pop(path, None)
        self.active.add(path)
        task = self.loop.create_task(self.process(path))
        self.running.add(task)
        task.add_done_callback(self.running.discard)

    async def process(self, path: Path):
        try:
            async with self.slots:
                await self.deliver(path)
        except HTTPException as exc:
            LOG.warning("Skipping %s: %s", path.name, exc.detail)
        except Exception:
            LOG.exception("Cannot process %s", path.name)
        finally:
            self.active.discard(path)
            if path in self.changed:
                self.changed.remove(path)
                self.schedule(path)

    def prepare(self, path: Path) -> tuple[str, str, bytes]:
        kind = path.parent.name
        check(
            kind in ROUTES and path.parent == self.settings.home / kind,
            "Unknown mailbox",
        )
        path = safe_file(path.parent, path.name)
        check(
            path.is_file() and path.stat().st_size <= MAX_JSON,
            "Missing or oversized JSON",
        )
        doc = decode(path.read_bytes())
        key = identifier(doc, ROUTES[kind])
        check(path.stem == key, "Filename must match the document ID")
        if kind == "outbox":
            files = attachments(self.settings.home, kind, doc)
            validate_command(doc, has_attachments=bool(files))
        else:
            check(
                isinstance(doc.get("trigger"), dict)
                and isinstance(doc.get("steps"), list)
                and doc["steps"],
                "Expected trigger and nonempty steps",
            )
        data = encode(doc)
        check(len(data) <= MAX_JSON, "Encoded JSON too large")
        return kind, key, data

    async def deliver(self, path: Path):
        kind, key, data = await asyncio.to_thread(self.prepare, path)
        digest = hashlib.sha256(data).hexdigest()
        row = self.db.execute(
            "SELECT digest,status FROM deliveries WHERE kind=? AND id=?", (kind, key)
        ).fetchone()
        if row and row[0] == digest and row[1] == "sent":
            return
        if row and row[0] != digest and kind == "outbox":
            LOG.warning("Refusing modified cmd_id %s. Use a new ID.", key)
            return
        attempt = int(bool(self.settings.phone_url))
        with self.db:
            self.db.execute(
                """
                INSERT INTO deliveries VALUES(?,?,?,'pending',?,NULL,unixepoch())
                ON CONFLICT(kind,id) DO UPDATE SET
                  digest=excluded.digest,status='pending',error=NULL,updated_at=unixepoch(),
                  attempts=CASE WHEN digest=excluded.digest THEN attempts+excluded.attempts
                                ELSE excluded.attempts END
            """,
                (kind, key, digest, attempt),
            )
        if not self.settings.phone_url:
            return
        error = ""
        try:
            async with self.client.stream(
                "POST",
                f"{self.settings.phone_url.rstrip('/')}/{kind}",
                content=data,
                headers={
                    "Content-Type": "application/json",
                    "Authorization": f"Bearer {self.settings.token}",
                },
            ) as response:
                if not response.is_success:
                    error = f"HTTP {response.status_code}"
        except httpx.HTTPError as exc:
            error = type(exc).__name__
        with self.db:
            self.db.execute(
                """
                UPDATE deliveries SET status=?,error=?,updated_at=unixepoch()
                WHERE kind=? AND id=?
            """,
                ("failed" if error else "sent", error or None, kind, key),
            )
        if error:
            LOG.warning("%s/%s not accepted (%s), pending next sync", kind, key, error)
        else:
            LOG.info("Phone accepted %s/%s", kind, key)

    async def close(self):
        self.observer.stop()
        await asyncio.to_thread(self.observer.join)
        self.changed.clear()
        for timer in self.pending.values():
            timer.cancel()
        for task in self.running:
            task.cancel()
        await asyncio.gather(*self.running, return_exceptions=True)
        self.db.close()


def create_app(settings: Settings | None = None, *, transport=None) -> FastAPI:
    settings = settings or Settings.from_env()
    home = settings.home

    @asynccontextmanager
    async def lifespan(app):
        for folder in (
            "inbox",
            "inbox/files",
            "inbox/results",
            "outbox",
            "outbox/files",
            "skills",
        ):
            directory = home / folder
            directory.mkdir(parents=True, exist_ok=True)
            if directory.resolve() != directory:
                raise ValueError(f"Unexpected mailbox link: {folder}")
        async with httpx.AsyncClient(
            timeout=10, follow_redirects=False, trust_env=False, transport=transport
        ) as client:
            dispatcher = Dispatcher(settings, client)
            app.state.dispatcher = dispatcher
            try:
                yield
            finally:
                await dispatcher.close()

    async def auth(request: Request):
        actual = request.headers.get("authorization", "").encode()
        if not hmac.compare_digest(actual, f"Bearer {settings.token}".encode()):
            raise HTTPException(
                401, "Invalid bearer token", headers={"WWW-Authenticate": "Bearer"}
            )

    app = FastAPI(
        title="Steward PcBridge",
        version="0.4.0",
        lifespan=lifespan,
        dependencies=[Depends(auth)],
        docs_url=None,
        redoc_url=None,
        openapi_url=None,
        redirect_slashes=False,
    )

    @app.get("/health")
    async def health():
        dispatcher = app.state.dispatcher
        counts = dict(
            dispatcher.db.execute(
                "SELECT status,count(*) FROM deliveries GROUP BY status"
            )
        )
        return {
            "ok": True,
            "version": app.version,
            "phone_configured": bool(settings.phone_url),
            "queued": len(dispatcher.pending) + len(dispatcher.active),
            "deliveries": counts,
        }

    @app.post("/sync", status_code=202)
    async def sync():
        return {"ok": True, "scheduled": app.state.dispatcher.scan()}

    @app.post("/inbox")
    async def inbox(request: Request):
        raw = await read_body(request, MAX_TICKET)
        return await asyncio.to_thread(
            lambda: store_ticket(home, decode(raw, MAX_TICKET))
        )

    @app.put("/inbox/files/{name}")
    async def upload(name: str, request: Request):
        path = safe_file(home / "inbox" / "files", name)
        data = await read_body(request, MAX_FILE)
        created = await asyncio.to_thread(publish, path, data)
        return {
            "ok": True,
            "path": f"inbox/files/{name}",
            "created": created,
            "size": len(data),
            "sha256": hashlib.sha256(data).hexdigest(),
        }

    @app.get("/outbox/files/{name}")
    async def download(name: str):
        path = safe_file(home / "outbox" / "files", name)
        check(path.is_file(), "Unknown attachment", 404)
        check(path.stat().st_size <= MAX_FILE, "Attachment too large", 413)
        return FileResponse(path, filename=name, media_type="application/octet-stream")

    @app.post("/tools/{tool}")
    async def document_tool(tool: str, request: Request):
        return await asyncio.to_thread(
            run_tool, home, tool, decode(await read_body(request))
        )

    return app


if __name__ == "__main__":
    uvicorn.run(
        create_app(),
        host=private_address(os.environ.get("STEWARD_BIND", "127.0.0.1")),
        port=int(os.environ.get("STEWARD_PORT", "8788")),
        proxy_headers=False,
        access_log=False,
    )
