# Steward V0.3.2 验收报告

2026 年 12 月 16 日 · Windows 本机构建 · 荣耀 X50i / MagicOS 8.0 实机已验证 V0.3.1 多模态闭环，V0.3.2 完成全量可靠性与长跑防泄漏加固

本版在已通过荣耀 X50i 实机多模态调研闭环的 V0.3.1 基础上，系统修复了两轮深度工程审计发现的全部 P0/P1 缺陷，并补齐回归单测与 Git 版本化治理。

## 交付与可覆盖性

| 核验项 | 结果 |
| --- | --- |
| 安装包 | `Steward-0.3.2-X50i-debug.apk` |
| 包名与版本 | `dev.steward` · versionName `0.3.2` · versionCode `10` |
| SDK | minSdk 31，targetSdk 34，compileSdk 34 |
| 数据与协议 | Room 版本保持 1，原表结构不变；Shizuku 工作进程服务版本 7 |

## 测试结果

本机使用 Temurin JDK 17.0.21.1、Android SDK Platform 34、Build Tools 34.0.0、Gradle Wrapper 8.9、Python 3.12.10。双端联调测试 `PairedBridgeTest` 与全量 V0.3.2 回归用例均已启用执行。

| 项目 | 结果 |
| --- | --- |
| Gradle `:app:assembleDebug` | 成功 |
| Gradle `:app:testDebugUnitTest` | **178 项通过**，0 失败，0 跳过（含真实 Ktor ↔ FastAPI 回环） |
| PcBridge `pytest` | **38 项通过**，0 失败，1 跳过（可选浏览器项） |
| 合计 | **216 项通过** |
| Android `:app:lintDebug` | 0 错误，3 条依赖更新提醒 |

Lint 提醒涉及 AndroidX Core KTX、Room KTX 和 Room Compiler。pytest 提示 Starlette TestClient 的 httpx 兼容接口已弃用。本次保留原依赖版本，未关闭相关检查。

## 重点核验

| 路径 | 自动化证据 |
| --- | --- |
| 视觉协议 | MockWebServer 收到纯文本首轮。每个调用 ID 先配齐文字回执，随后仅在 `user.content` 发送 `image_url`。验证三档细节、同轮多图、跨轮旧图替换、原始 assistant 与推理字段回传。 |
| 工作屏位图 | Robolectric Android 14 原生图形模式验证无焦点窗口、行间距与像素步长、编号、坐标缩放、遮挡遮罩、JPEG 解码及 350 KiB 上限。覆盖主屏、无帧、密码框、敏感标记、支付确认、取帧时切窗与同窗内容更新。 |
| 卡片与动作 | 跨列卡片、嵌套独立按钮、阅读顺序、长文本截断、精确定位和原始字段保护。控件失效或拒绝操作会返回观察。结果不明时不重放动作，先核对页面。 |
| 定向返回 | 优先页面按钮。无按钮时核对应用与会话，只允许向当前 Shizuku 非零屏发送一次 `/system/bin/input -d <id> keyevent 4`。覆盖失权、切屏、覆盖窗口、按钮拒绝、普通内容刷新及 Binder 失败。 |
| 长任务 | 机主 `AGENT_TASK` 预算 24 步，其他普通事件 16 步。最后 4 步提示收口，整任务 300 秒，单次模型请求 120 秒。默认 `deepseek-flash`、思考开启、`max` 和 16,384 输出 token。 |
| 手机与电脑 | 真实 Ktor 和 FastAPI 在回环地址连接。模拟模型与图像，经临时 outbox 发送 `AGENT_TASK`，依次读树、请求画面、完成并回传 `REPORT`。核对 Room 任务记录、同名 JSON 和 Markdown，均未出现测试图像编码或私有推理标记。验证普通机主指令和摘要保留，已识别凭据会过滤。 |

防抖合并器、非阻塞泳道、Runtime、存储、路由、手机 HTTP 服务和 Mailbox 与 V0.2.5 基线按文件 SHA-256 核对一致。保留 `stateRevisions` 与内容事件分离、输入归一化、`captureWithRetry`、自动回报和离线队列。没有新增业务心跳、Root 依赖或启动电脑交互式 Agent 的入口。源码包排除私有配置、虚拟环境、信箱、应用数据库、签名私钥和构建缓存。

## 留给荣耀 X50i 的真机核验

1. 覆盖安装后核对原有授权、模型和配对设置，重新建立 Shizuku 工作屏。保持主屏显示另一个应用，记下实际工作屏 ID。
2. 选一个已授权应用，在图文列表核对卡片聚合、文字去重、空图标标号和实际点击目标。用只读任务要求模型查看封面，检查 `see_screen` 的尺寸与编号回执。设备像素、画面时序和云端真实识图效果仍待验证。
3. 到没有文字返回按钮的详情页，确认 `press_back` 仅退出工作屏上的详情页，主屏焦点和内容保持不变。普通本地虚拟屏没有 Shizuku 定向按键。
4. 用新命令 ID 下发一条只读调研任务。核对电脑收到 `REPORT` 的两份文件，检查原始指令、来源、结果和工具轨迹。若有常驻旧版 PcBridge，手动重启后可从认证的 `/health` 核对版本。

截图只在模型请求时生成。应用可能通过自绘或图片显示无障碍服务无法识别的敏感内容。启用界面操作前请核对授权范围。
