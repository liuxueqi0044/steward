# Steward V0.4.0 自动化验收报告

2026-12-16 · Windows 本机 · 基线为本地 Steward V0.3.3（11）及 PcBridge V0.3.2

**共 334 项通过，失败 0，错误 0，跳过 0。** 逐项名称和用时见 [TEST-CASES.md](TEST-CASES.md)。本次验证范围是本机编译、测试、回环联调与签名。没有连接手机、安装 APK、操作荣耀设备、调用真实 DeepSeek、读写日常信箱或重启现网 PcBridge。真机清单在文末。

## 交付和覆盖安装

| 项目 | 已核对的结果 |
| --- | --- |
| 安装包 | `Steward-0.4.0-X50i-debug.apk`，14,943,727 字节 |
| 包与版本 | `dev.steward`，versionName `0.4.0`，versionCode `12`，minSdk 31，targetSdk / compileSdk 34 |
| APK SHA-256 | `910676451d3d36ce1a3741dcc1d999207ab3db386a651710eb64e214532d84bf` |
| 证书 SHA-256 | `7e934caa43b44e4b3b93ece2e8a2caf412728e4cf75badfdafbcf2a85e663c9d` |
| 签名及对齐 | Android Build Tools 34.0.0 的 apksigner 验证 v2 签名成功，zipalign -c 4 成功。用 aapt 对比本地 V0.3.3（11）与新版，包名及签名证书相同，版本号递增。 |
| Room | [手写 MIGRATION_1_2](StewardApp/app/src/main/java/dev/steward/StorageV2.kt) 和 [已导出 2.json](StewardApp/app/schemas/dev.steward.StewardDb/2.json)。保留 [1.json](StewardApp/app/schemas/dev.steward.StewardDb/1.json)。没有破坏性降级或重建兜底。 |
| 电脑端 | PcBridge 源码及 `/health` 版本为 `0.4.0`。已运行的旧进程未更换，待机主选择时间切换。 |

覆盖安装的静态条件已满足。假如手机所装版本来自另一份调试密钥，Android 仍会拒绝覆盖。更新前留存自己的备份，若系统报告签名不符，停止并核对安装来源。请勿卸载或清除数据。V2 数据库没有降回 V1 的迁移路径。

## 本次全量结果

| 项目 | 结果 | 核验内容 |
| --- | ---: | --- |
| Gradle | 55 / 55 任务执行成功 | 新工作目录构建，40 秒，assembleDebug、testDebugUnitTest、lintDebug 全部完成 |
| Android | 244 / 244 | 41 个 JUnit 测试套件，含 Robolectric SDK 34、Room、MockWebServer、Ktor 与 PairedBridgeTest |
| PcBridge | 86 / 86 | 使用项目已有 Python 虚拟环境。含旧协议、新字段校验、幂等投递、简报、发票、Excel、静态 HTML 打印 |
| SQLite 附加测试 | 4 / 4 | 从 Android 源文件提取实际建表、触发器与查询 SQL，以真实 FTS5 和 FTS4 均执行一次功能和计时测试 |
| Android Lint | 0 错误，5 警告 | 1 项 PrivateApi 为既有工作屏本地输入法反射，4 项 GradleDependency 为 Core、Room 运行库及编译器、WorkManager 更新提示 |
| pytest 提示 | 1 条警告 | FastAPI TestClient 依赖的 Starlette 提示 httpx 将弃用。未更改现网虚拟环境。 |

阶段数字为当时的回归快照，彼此重叠，不重复计入 334 项。Stage 1 有 201 项 Android 通过，Stage 2 有 219 项 Android 通过及 4 项 SQLite 附加测试，Stage 3 首轮 Android 236 项、PcBridge 86 项通过。随后补齐等待运行时与边界回归，最终以表中全量结果为准。

### Stage 1 · 数据、分段和执行隔离

- 按旧版导出的 schema 构建真实 SQLite V1 文件，写入事件、技能、会话回复、待传单与拓扑，再用正式 Room builder 打开。逐表核对内容、去重键、回执和 FTS 查询，另测 V2 全新建库、检查点持久化与清理。原始五张表全部保留。FTS 虚拟表与同步触发器由迁移和新建回调创建，Room 导出文件描述实体表。
- 用模拟模型核对最近 3 条页面原文、旧 DOM 单行摘要、并行工具 ID 成对、原始 assistant 与推理字段、按需图像、无连续双 user、16 步及文字超限压实、草稿上限与脱敏、跨段预算和收口提醒。压实后重置当前对话的调用 ID，保留动作账本。段末新图还没有送达时，在接力摘要标出需重看。
- 运行时覆盖安全检查点续跑、中断提交禁止盲重试、未确认操作必须重新核对后才能完成、每日预算拒绝新请求与离线挂单。工作屏首次使用时申请租约，测试并发 UI 互斥、退出释放、换屏检查，以及远程直回不等待 UI 租约。
- 逐项复查 V0.3.3 的工作屏标志、UserService 版本 8、本地输入法、72dp 可见高度、冷启动桌面定向重试、三态异常、凭据过滤和电脑回执。未引入 OCR、自动宏、第二工作屏、额外模型、外部数据库、周期性 Worker 或电脑交互式 Agent 调用。

### Stage 2 · 历史、事实及动作账本

- 近 10 条收发记录精确匹配会话与通知键，检查顺序、脱敏、排除当前批次和 2,400 字总限。测试全局、应用、会话范围，事实同键覆写、中文词项、Top-5 与 1,200 字限额、凭据和图像拒绝、TTL 到期及过期清理。
- 动作测试覆盖回复、评论、发送、发布、目标去重、跨段保留通知直回标记、匿名按钮补登记及近 7 天最多 10 条摘要。新任务获得的是近期记录提示。同任务可识别的重复提交会被拦截。无标题页面、改名或服务端未确认的互动仍需核实，不能把本地提交记录当作对端收件证明。
- Windows SQLite 3.49.1 内存库，2,001 条事实、8 个词项、100 次热查询。FTS5 中位 0.087 ms、P95 0.202 ms。FTS4 中位 0.264 ms、P95 0.343 ms。此数据仅覆盖 SQL 热查询，未包含手机 I/O、Room 调度或模型往返。荣耀系统可用模块及真实设备延迟待测。

### Stage 3 · 回复唤醒、人机接力和定时执行

- 测试等待前旧消息、不同会话和应用、回复回显、敏感信息、混合通知批次、有效回复、超时、旧通知按钮、并发恢复、取消、重启和重新读屏。只有命中的消息归入唤醒，原任务 ID、草稿与预算保留，其他通知继续走原路径。
- 测试构造 Android OneTimeWorkRequest、独立通知、两个不可变的一次性操作、无通知权限、时钟回拨和重新登记。定时测试覆盖 ONCE 重复投递、取消先到、DAILY 延迟与夏令时、间隔至少 24 小时、不补发积压任务。计时测试以注入时间和回调完成，不声称实机已跨日唤醒。
- PairedBridgeTest 使用真实临时 FastAPI 与 Ktor，分别绑定 `127.0.0.1:8788` 和 `127.0.0.1:8787`。原有技能、草稿、附件和 RPC 链路保留。增加 `max_episodes=2` 的 ONCE 指令，重复 POST 和重复触发到期回调，仅多一次模拟模型请求，生成独立任务。核对 REPORT、JSON、Markdown、段数及调度 ID，并检查仅由电脑确认回执产生的 `PENDING_SYNC → DONE` 记录。该回环用例已计入 Android 数量。
- 测试模型仅监听本机回环。PcBridge 用临时文件夹，真实日常信箱未参加测试。网络与触发器的设备表现留待实测。

## 怎样复现

使用 Temurin JDK 17.0.21.1、Gradle Wrapper 8.9、Android SDK 34、Build Tools 34.0.0、Python 3.12.10。使用仅含代码、依赖声明、示例和 schema 的独立目录。按 [PcBridge 测试说明](PcBridge/README.md) 准备测试环境。本次直接使用现有 `PcBridge\.venv\Scripts\python.exe`，在测试进程的 PYTHONPATH 中单独提供 Playwright 与 greenlet 可选依赖，用本机 Edge 执行离线浏览器用例，未向运行中的桥接环境安装包。请为复测使用临时 STEWARD_HOME 和空闲的回环端口，不要复用日常信箱。

```powershell
$env:STEWARD_HOME = Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
$env:STEWARD_BIND = '127.0.0.1'
$env:STEWARD_PHONE_URL = 'http://127.0.0.1:8787'
$env:NO_PROXY = '127.0.0.1,localhost'
$env:STEWARD_BROWSER = 'msedge'
$env:STEWARD_BRIDGE_PYTHON = (Resolve-Path .\PcBridge\.venv\Scripts\python.exe).Path
& $env:STEWARD_BRIDGE_PYTHON -B -m pytest -q -p no:cacheprovider .\PcBridge\test_pcbridge.py
& $env:STEWARD_BRIDGE_PYTHON -B -m pytest -q -s -p no:cacheprovider .\PcBridge\test_fact_index.py
.\StewardApp\gradlew.bat --console plain -p .\StewardApp :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

## 荣耀 X50i 实机验收清单（尚未执行）

1. **先核对原有数据。** 记录现有版本、允许列表、历史条数、已导入技能及待同步工单。覆盖安装后检查版本为 0.4.0、原配置及历史仍在，先跑四条消息离线演练。电脑端在机主选定的窗口手动切换到新版，再核验带令牌的健康检查。
2. **检查工作屏。** 服务启动前分别测试 Shizuku 未授权和已授权场景。自动建屏开关默认关闭。开启后，未授权应只显示提示，已授权应创建唯一非零工作屏。保持主屏在其他应用，核对副屏读树、点击、中文草稿、软键盘可见和定向返回。检查冷启动不因桌面过渡挂起。
3. **验证长任务。** 从测试信箱下发只读调研，在小红书搜索「AI手机Agent」，阅读两篇多图笔记。记录每篇标题、图中可核实内容及差异。让任务实际跨过首段，检查新段仍携带草稿及前段摘要，最终电脑 JSON 与 Markdown 均有结果且手机收到回执。执行期间用另一测试会话验证 RemoteInput 可以并行直回。
4. **验证防重。** 使用本人允许互动的测试账号和帖子，授权评论其中一篇一次，核对评论已上屏。再次下发同话题任务，检查近期动作提示、没有重复评论。若标题不稳定或上屏不明确，先人工核实再决定是否重试。
5. **核对三类唤醒。** 让测试会话进入等待，先发不同会话消息再发目标回复，核实仅原任务续跑。另试一分钟无回复超时。开启 allow_wait，以测试验证页检查继续前先读屏、取消转工单和 30 分钟超时。确保通知权限和验证渠道可用，不使用真实支付。
6. **测试定时和预算。** 用只读任务验证 ONCE、重复提交、DAILY、取消、重启后仍生效及省电状态下的实际到达时间。按 [Android 延迟工作说明](https://developer.android.com/develop/background-work/background-tasks/persistent/getting-started/define-work)，初始延迟是最短等待时间。若服务未运行，到期事件留待下次启动。最后用独立小额度核对 DAILY_BUDGET，恢复本人设置。Token 上限按已回报的使用量判断，在途请求可能超出目标值。
