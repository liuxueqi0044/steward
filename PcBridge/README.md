# Steward 电脑桥接端 V0.4.0

PcBridge 在 Windows 上运行一个 FastAPI 进程。手机把复杂工单和附件交给电脑。电脑只把工单保存到 `mailbox/inbox/`，供机主事后主动打开查阅。电脑端监听命令和技能目录，将写入的结果推送到手机。空闲时不做定时查询。程序不会启动或操作 Codex、Antigravity、Gemini 等交互式 Agent。

## 先在本机验证

在当前文件夹打开 PowerShell。以下命令使用 Python 3.12 和独立虚拟环境。首次安装需要联网，测试只用临时目录、模拟手机和本机回环地址。

```powershell
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install --index-url https://pypi.org/simple -r requirements-dev.txt
.\.venv\Scripts\python.exe -m pytest -q -p no:cacheprovider .\test_pcbridge.py
```

只运行服务时可以将第二行中的 `requirements-dev.txt` 换成 `requirements.txt`，省去测试依赖。使用一个本机 NTFS 目录存放信箱，不要让多个服务进程共用它。

## 配对和启动

### 推荐使用 Tailscale

将手机和电脑接入同一受信任的 Tailscale 网络，确认两端都在线，访问规则允许手机向电脑的 8788 端口提交工单，也允许电脑向手机的 8787 端口下发指令。以下地址是示例，请换成各自的 Tailscale IPv4 地址。在手机“模型与电脑”中填写同一组电脑 IP 和手机 IP，不带协议或端口。

从 **Steward 根目录** 运行以下命令。启动脚本只在指定电脑地址监听，使用配置的手机地址下发。首次运行会准备 Python 环境和依赖。若没有预设 `STEWARD_TOKEN`，脚本会提示输入与手机一致的独立配对令牌。

```powershell
.\Start-Bridge.ps1 -ComputerIP 100.75.12.8 -PhoneIP 100.88.31.20
```

用 `Ctrl+C` 停止。保留默认信箱或沿用原有 `STEWARD_HOME`，升级时无需重建 SQLite 数据库。Tailscale IPv4 范围为 `100.64.0.0/10`，即第二段为 64 到 127。请用设备实际分配的地址。没有配置 Tailscale 时，可选择下方可信局域网方式。两种连接均使用相同的配对令牌认证。

### 可信局域网或手动启动

以下命令从 **Steward 根目录** 运行，当前目录中应能看到 `PcBridge` 文件夹。如果刚在 `PcBridge` 目录完成验证，先执行 `Set-Location ..`。已安装依赖的 `PcBridge\.venv` 可直接使用，无需激活虚拟环境、运行 `.ps1` 或修改执行策略。

1. 手机和电脑连接同一个可信 Wi-Fi。在手机的“模型与电脑”中，电脑 IP 填 `192.168.1.99`，手机 IP 填 `192.168.1.6`，两处均省略协议和端口。如地址发生变化，用 `ipconfig` 核对电脑 IPv4，并同步更新手机设置和下方命令。
2. 两端沿用同一个独立的配对令牌，长度为 32 至 256 个可见 ASCII 字符，不含空格。**不要使用 DeepSeek 或其他服务的 API Key**。首次配对可在根目录运行 `.\PcBridge\.venv\Scripts\python.exe -B -c "import secrets; print(secrets.token_urlsafe(32))"`，将生成的随机令牌存入密码管理器并填入手机。不要把令牌写进信箱、代码或命令行历史。
3. 在 PowerShell 中粘贴下面一整行，看到提示后输入或粘贴配对令牌并回车。电脑监听 `192.168.1.99:8788`，向手机 `192.168.1.6:8787` 推送。手机端保存并启动后，点“立即同步”。

```powershell
& { $old = $env:STEWARD_BIND,$env:STEWARD_PORT,$env:STEWARD_PHONE_URL,$env:STEWARD_TOKEN; try { $env:STEWARD_BIND = '192.168.1.99'; $env:STEWARD_PORT = '8788'; $env:STEWARD_PHONE_URL = 'http://192.168.1.6:8787'; $env:STEWARD_TOKEN = [System.Net.NetworkCredential]::new('', (Read-Host '输入手机端配对令牌' -AsSecureString)).Password; if ($env:STEWARD_TOKEN -cnotmatch '\A[\x21-\x7E]{32,256}\z') { throw '配对令牌须为 32 至 256 个可见 ASCII 字符，不能有空格' }; & .\PcBridge\.venv\Scripts\python.exe -B .\PcBridge\pcbridge.py } finally { $env:STEWARD_BIND,$env:STEWARD_PORT,$env:STEWARD_PHONE_URL,$env:STEWARD_TOKEN = $old } }
```

使用 `Ctrl+C` 停止。命令结束时会恢复本窗口原有的四个环境变量。令牌以掩码方式输入，运行期间会以明文保存在进程环境中。`STEWARD_HOME` 可指定信箱目录，默认为脚本同级的 `mailbox`。首次启动自动建目录和 SQLite 数据库。仅做本机测试时，将命令中的 `STEWARD_BIND` 设为 `127.0.0.1`，将 `STEWARD_PHONE_URL` 设为 `''`，外发指令会保留在本地。

监听地址和手机地址都只接受 IP 字面量。支持回环、RFC 1918 的 `10.0.0.0/8`、`172.16.0.0/12`、`192.168.0.0/16` 及 Tailscale 的 `100.64.0.0/10`。电脑端还保留原有 Tailscale IPv6 地址段。公网、域名、`0.0.0.0` 和带用户凭据的 URL 会被拒绝。切换 Tailscale 时，将两端地址换为各自的 Tailscale IPv4 即可。

局域网直连使用明文 HTTP。令牌、消息和附件可能被同网段有监听能力的设备看到。仅在可信隔离网络使用直连，跨网或处理敏感内容时请使用 Tailscale。请勿把端口转发到公网。若无法连通，核对两端 IP、Wi-Fi 客户端隔离和 Windows 私有网络防火墙是否允许指定设备访问 8788 端口。

## 验证收件、发票解析和推送

在 PcBridge 目录另开一个 PowerShell 窗口，把 `$base` 改为前一步实际监听的地址。以下示例只上传模拟数据，不会创建外发命令。

```powershell
$base = "http://192.168.1.99:8788"
$token = [System.Net.NetworkCredential]::new("", (Read-Host "输入配对令牌" -AsSecureString)).Password
$headers = @{ Authorization = "Bearer $token" }

Invoke-RestMethod "$base/health" -Headers $headers
Invoke-RestMethod "$base/inbox" -Method Post -InFile .\examples\task_demo.json -ContentType "application/json" -Headers $headers
Invoke-RestMethod "$base/inbox/files/invoice.txt" -Method Put -InFile .\examples\invoice.txt -ContentType "application/octet-stream" -Headers $headers
$payload = '{"task_id":"invoice_demo","attachments":["inbox/files/invoice.txt"]}'
Invoke-RestMethod "$base/tools/parse_invoice" -Method Post -Body $payload -ContentType "application/json" -Headers $headers | ConvertTo-Json -Depth 5
```

默认信箱中应出现 `inbox/task_demo.json`、`inbox/task_demo.md`、`inbox/files/invoice.txt` 和 `inbox/results/invoice_demo.invoice.json`。演示总额为 `135.00`。可对照[生成的示例简报](examples/task_demo.md)检查展示内容。如果旧版本已使用相同演示 ID，请复制示例并修改 `task_id`，原信箱记录会保留。

`examples/cmd_demo.json` 是测试草稿，默认 `auto_execute=false`。`examples/extract_invoice_to_pc.json` 是默认禁用的技能。示例技能的备用模型名为 `deepseek-flash`，模型请求由手机发出，电脑桥接端不调用模型。配置好手机后，可把示例中的包名与会话名换成授权测试目标，再复制到对应目录。手机端决定是否允许目标应用和动作。

```powershell
Copy-Item .\examples\cmd_demo.json .\mailbox\outbox\
Copy-Item .\examples\extract_invoice_to_pc.json .\mailbox\skills\
Invoke-RestMethod "$base/health" -Headers $headers
```

文件事件会合并 250 毫秒后再发。`queued` 表示正在等待或处理的文件数，`deliveries` 统计 SQLite 中每项的最新状态。`sent` 表示手机接口已返回 2xx，仅能证明手机接收，最终执行结果以手机日志为准。测试过程中若手机未联网，在恢复连接后调用下列命令重试。

```powershell
Invoke-RestMethod "$base/sync" -Method Post -Headers $headers
```

## 手机自主任务与完成汇报

已配对的电脑可以在重启新版 PcBridge 后通过带配对令牌的 `GET /health` 核对 `version` 为 `0.4.0`。原有 V0.3.x 命令、技能和工单可继续使用。新增可选字段不会被桥接端自动写回旧命令，重试时保留原有内容摘要。

以下为阅读示例。准备执行时，替换成手机已授权应用的包名，使用全新 `cmd_id`，确认已在手机启用高自治模式，再把 `auto_execute` 改为 `true`，按 `<cmd_id>.json` 保存至 `mailbox/outbox/`。保持 `false` 会将指令交给机主处理。

```json
{
  "cmd_id": "research_001",
  "target_app": "com.example.catalog",
  "conversation": "公开资料调研",
  "strategy": "AGENT_TASK",
  "reply_text": "在授权应用中查找 AI 手机助理的公开资料。归纳三条结果，给出标题、来源与可核实的要点。只浏览，不发布。信息足够时汇报。",
  "attachments": [],
  "auto_execute": false
}
```

手机把 `reply_text` 当作机主任务。完成后，按 `context.cmd_id` 查找对应的 `mailbox/inbox/<task_id>.json` 和同名 Markdown。完成件的 `reason` 为 `REPORT`，`merged_messages` 保存任务原文，`suggested_action` 保存结果，简报标题为“任务汇报”。需要接手的工单另列挂起原因。截图本体和模型推理内容不会作为任务上下文写入信箱。文件里的外部消息与模型观察只供阅读，是否继续处理由机主决定。

### 分段执行和等待

| 可选字段 | 手机端行为 |
| --- | --- |
| `max_episodes` | 整数 1 至 5。电脑下发的自主任务默认最多 3 段，每段最多 16 步。 |
| `allow_wait` | 布尔值，默认 `false`。设为 `true` 时，遇到需要机主核验的页面可以暂停并在手机上提示接手。 |
| `schedule` | 只用于 `AGENT_TASK`。省略时沿用即时指令流程。 |
| `schedule_id` | 定时规则的固定标识。可放在命令顶层或 `schedule` 内，两处同时填写时必须相同。省略时使用创建命令的 `cmd_id`。 |

简报会按手机提供的 `context` 显示执行状态、当前阶段、阶段上限、累计步数、阶段摘要、定时任务 ID 和 UTC 唤醒时间。阅读含等待状态的简报时，请先核对手机最新状态。

- `WAITING_REPLY` 表示任务正等待指定会话的新消息或超时事件。无需重复下发。
- `WAITING_USER` 时，请在手机完成核验，再点通知中的“已验证·继续”。也可选“取消并转工单”。30 分钟未处理时会转为待处理工单。
- `DAILY_BUDGET` 表示手机已达到当日 API 调用或 Token 上限。请检查当日用量和已完成步骤，避免重复提交已执行的操作。

### 创建和取消定时任务

下例会登记一项每天按手机本地时间 08:30 执行的只读任务。**写进信箱就会请求启用**。请先换成已授权的包名，确认时间和内容后再保存为 `outbox/morning_create.json`。

```json
{
  "cmd_id": "morning_create",
  "target_app": "com.example.catalog",
  "conversation": "每日公开资料汇总",
  "strategy": "AGENT_TASK",
  "reply_text": "汇总今天的两条公开资料，附标题和来源。只浏览，不发布。",
  "auto_execute": true,
  "max_episodes": 2,
  "allow_wait": false,
  "schedule_id": "morning_01",
  "schedule": { "kind": "DAILY", "daily_hhmm": "08:30", "enabled": true }
}
```

启用时必须有非空任务内容和 `auto_execute=true`。`enabled` 省略时默认为 `true`。仅支持以下两种时间格式。

- `DAILY` 使用 24 小时制的 `HH:mm`，每天最多一次，执行间隔至少 24 小时。
- `ONCE` 使用 Unix 毫秒时间戳 `run_at_epoch_ms`，必须为 1 到 253402300799999 的整数。例如将上面的 `schedule` 替换为 `{"kind":"ONCE","run_at_epoch_ms":1893456000000}`。另建任务时请同时更换指令和规则 ID。

定时任务由手机上的 WorkManager 唤醒，实际执行时间可能受系统省电和调度策略影响。每次执行生成独立的 `task_id`。电脑端按文件事件推送一次，空闲时不轮询。

取消时保留原规则的 `schedule_id`，使用**新的** `cmd_id`。把下例另存为 `outbox/morning_cancel.json`。无需附上原指令、执行时间或 `auto_execute`。

```json
{
  "cmd_id": "morning_cancel",
  "target_app": "com.example.catalog",
  "conversation": "每日公开资料汇总",
  "strategy": "AGENT_TASK",
  "schedule": { "schedule_id": "morning_01", "enabled": false }
}
```

重复投递同一取消指令不会产生新任务。手机保留已取消的规则标识，避免离线积压的旧指令重新启用它。修改已登记的任务时，先取消旧规则，再使用**全新的 `schedule_id` 和 `cmd_id`** 创建。删除电脑上的 JSON 文件不会取消手机已登记的规则。

## 协议和重试

每个接口都需要 `Authorization: Bearer <token>`，令牌限定 32 至 256 个可见 ASCII 字符。除文件传输外均使用 UTF-8 JSON。

| 接口 | 用途 |
| --- | --- |
| `GET /health` | 获取本进程状态和投递计数，不主动联系手机 |
| `PUT /inbox/files/{name}` | 上传原始字节，返回相对路径、字节数、SHA-256 和是否新建 |
| `POST /inbox` | 生成同名 JSON 和 Markdown 工单，必填 `task_id`、`source`、`conversation`、`reason`、`merged_messages`，其余字段保留 |
| `GET /outbox/files/{name}` | 读取单个下行附件 |
| `POST /sync` | 立即返回 202 并安排一次扫描，可由手机上线事件触发 |
| `POST /tools/parse_invoice` | 提取有文本层的 PDF 或 UTF-8 文本中的发票号码、日期、总额及文本预览 |
| `POST /tools/compare_excel` | 比较两个 xlsx 的首个工作表，返回 `changes` 和差异表的 `attachments` |
| `POST /tools/html_to_pdf` | 可选的本机浏览器工具，离线打印单个 HTML 文件，默认关闭 |

- 工单、命令和技能 ID 使用 1 至 96 个 ASCII 字母、数字、下划线或连字符。文件名应与对应 ID 一致。避免 Windows 设备保留名。`POST /inbox` 接受最多 8 MiB 的 UTF-8 JSON，工具请求、下发命令和技能仍限制为 256 KiB。
- 每份工单或命令最多引用 16 个附件，单个最大 32 MiB。先上传或放好文件，再投递 JSON。仅支持 `inbox/files/<文件名>` 和 `outbox/files/<文件名>`，文件名支持中文，1 至 180 个字符。不得使用子目录、符号链接或 Windows 非法字符。技能中的 `inbox/invoices/` 在手机端映射为统一的上传路径。
- 已有工单和上传附件按内容去重。相同 ID 或文件名对应不同内容时，服务返回 409 并保留原件。建议附件名带工单 ID。重试时不要重新生成时间戳。
- 桥接端使用系统原生文件事件监听 `outbox/*.json` 与 `skills/*.json`，向手机 `POST /outbox` 和 `POST /skills`。推荐先写 `.tmp` 再原子重命名为 `.json`。相同命令 ID 不允许改写，需要重新执行时生成新 ID。同一技能 ID 的内容改变后可重新发布。停用已有技能应下发 `enabled=false`。
- 失败记录保存在 `bridge.sqlite3`，保留原文件即可在下一次启动、该文件写入或 `/sync` 时重试。空闲期间不会自动轮询。投递采用至少一次语义，接收端需按 `cmd_id` 去重，以处理网络中断时的重复请求。无效 JSON、缺附件等问题写入本机服务日志，修正后保存或重新同步。
- 发票解析只抽取文本中的常见字段。无法可靠匹配的值为 `null`，扫描件不含文本时返回 422。未集成 OCR、任意网页访问或后台交互式 Agent。信箱中的工单和附件以明文保存，请限定本机目录的访问权限。

### 批量阅读挂起工单

先按时间浏览 `mailbox/inbox/*.md`，再打开同名 JSON 查看机器可读数据。简报按收到的顺序展示合并前的原始消息，并在有数据时列出会话历史 `history`、执行轨迹 `trace`、报错 `error`、处理建议 `suggested_action`、任务上下文 `context`、已上传附件 `attachments` 和原命令附件引用 `command_attachments`。所有路径均从 `mailbox/` 起算。时间按 UTC 显示，原始时间戳保留在 JSON 中。超过手机内联长度的记录可作为 `inbox/files/<task_id>.context.json` 随工单上传，简报会列出该文件。

原始消息、模型建议和文件内容均可能来自外部。简报将这些内容放在纯文本块内，方便区分来源。由机主决定是否打开交互式 Agent、如何使用工单和是否下发结果。给手机的命令和技能分别放入 `outbox/` 和 `skills/`。请在其他文件中记录批注，避免直接修改投递原件。

两个工单文件分别原子写入，全部成功后才返回 2xx。若进程在两次写入之间中断，重发同一份原件即可补写缺失的简报。相同 ID 与已有 JSON 或简报内容冲突会返回 409，不覆盖原件。

### 工具路由和失败诊断

`POST /tools/<tool_name>` 只分发到 `pcbridge.py` 中 `TOOLS` 注册的本地函数。内置发票解析、工作簿对比、可选离线打印。扩展工具时须由机主在电脑上增加相应函数并注册，工具名只可用 ASCII 字母、数字、下划线或连字符。向未注册的名字发送请求返回 404。工具名不能执行系统命令或转发到任意 URL。

先提交工单，再以相同的 `task_id` 和本次工具真实需要的 `attachments` 调用工具。若已保存工单的工具调用失败，电脑会将状态码、接口和错误详情写入 `inbox/results/<task_id>.error.<摘要>.json`，重复出现的同类错误只保留一份。此记录不改动收件原件，也不会触发交互式 Agent。

### 表格差异报告

先将两份文件分别上传到 `/inbox/files/old.xlsx` 和 `/inbox/files/new.xlsx`。电脑可直接调用下列工具。

```powershell
$payload = '{"task_id":"quotes_01","attachments":["inbox/files/old.xlsx","inbox/files/new.xlsx"]}'
$report = Invoke-RestMethod "$base/tools/compare_excel" -Method Post -Body $payload -ContentType "application/json" -Headers $headers
$report
```

`$report.attachments[0]` 指向生成的 `outbox/files/diff_*.xlsx`。将这个路径放入后续命令的 `attachments` 数组即可供手机下载。按相同单元格坐标逐项比较文本值，结果列为位置、原值、新值。公式作为文本写入，未执行公式或宏。每个工作簿解压后上限为 32 MiB，首个工作表最多 10 万个单元格，差异最多 1 万项。

### 可选的浏览器打印

如需用本机 Edge 把静态 HTML 排版成 A4 PDF，在 Steward 根目录的 PowerShell 中先执行以下命令，再启动或重启 PcBridge。

```powershell
.\PcBridge\.venv\Scripts\python.exe -m pip install --index-url https://pypi.org/simple -r .\PcBridge\requirements-browser.txt
$env:STEWARD_BROWSER = "msedge"
```

也可选择已安装的 `chrome`，或用 Playwright 安装的 `chromium`。将一个不超过 1 MiB 的 UTF-8 HTML 文件上传到 `/inbox/files/report.html`，再调用工具。

```powershell
$payload = '{"task_id":"print_01","attachments":["inbox/files/report.html"]}'
Invoke-RestMethod "$base/tools/html_to_pdf" -Method Post -Body $payload -ContentType "application/json" -Headers $headers
```

浏览器使用独立的临时上下文并禁用脚本、下载和网络访问。排版样式可内联，图片请用 data URI。返回的 `attachments` 指向 `outbox/files/print_*.pdf`。测试时未指定浏览器会跳过这项可选的渲染测试。
