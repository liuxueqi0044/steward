package dev.steward

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.Settings as SystemSettings
import android.text.InputType
import android.view.View
import android.widget.*
import dev.steward.core.Topology
import dev.steward.ui.UiControl
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal fun eventStateLabel(state: String): String = when (state) {
    "DONE" -> "完成"
    "PENDING_SYNC" -> "待传电脑"
    "PARKED" -> "挂起"
    "QUEUED" -> "等待"
    "RUNNING" -> "执行中"
    "WAITING_REPLY" -> "等回复"
    "WAITING_USER" -> "等验证"
    "SCHEDULED" -> "已定时"
    "CANCELLED" -> "已取消"
    else -> "失败"
}

class MainActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val green = Color.rgb(5, 92, 75)
    private val ink = Color.rgb(23, 42, 39)
    private val muted = Color.rgb(83, 103, 98)
    private lateinit var content: LinearLayout
    private lateinit var access: TextView
    private val workDisplay get() = checkNotNull(StewardService.workDisplay) { "请先保存并启动服务" }
    private lateinit var selectedFolder: TextView
    private lateinit var preview: ImageView
    private val dp: Float get() = resources.displayMetrics.density
    private fun d(px: Int) = (px * dp).toInt()
    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = d(radius).toFloat()
    }
    private fun card(): LinearLayout = LinearLayout(this).also {
        it.orientation = LinearLayout.VERTICAL
        it.background = rounded(Color.WHITE, 19)
        it.setPadding(d(17), d(15), d(17), d(16))
        content.addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(12) })
    }
    private fun LinearLayout.label(value: String, size: Int = 14, color: Int = muted, bold: Boolean = false) =
        TextView(this@MainActivity).also {
            it.text = value
            it.textSize = size.toFloat()
            it.setTextColor(color)
            it.setLineSpacing(d(3).toFloat(), 1f)
            if (bold) it.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            it.setPadding(0, d(3), 0, d(5))
            addView(it)
        }
    private fun LinearLayout.field(name: String, value: String, hint: String = "", secret: Boolean = false): EditText {
        label(name, 13, ink, true)
        return EditText(this@MainActivity).also {
            it.setSingleLine()
            it.textSize = 15f
            it.minHeight = d(48)
            if (secret) {
                it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                it.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            }
            it.hint = hint
            it.setText(value)
            it.setTextColor(ink)
            it.setHintTextColor(Color.rgb(107, 121, 119))
            addView(it, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = d(5) })
        }
    }
    private fun LinearLayout.row() = LinearLayout(this@MainActivity).also {
        it.orientation = LinearLayout.HORIZONTAL
        addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = d(6) })
    }
    private fun LinearLayout.action(title: String, primary: Boolean = false, run: () -> Unit) {
        val child = Button(this@MainActivity).apply {
            text = title
            isAllCaps = false
            textSize = 14f
            minWidth = 0
            minHeight = d(48)
            setPadding(d(6), d(6), d(6), d(6))
            background = rounded(if (primary) green else Color.rgb(231, 242, 237), 12)
            setTextColor(if (primary) Color.WHITE else green)
            setOnClickListener {
                try { run() } catch (e: Exception) { notifyUser(e.message?.take(100) ?: "暂时无法执行") }
            }
        }
        addView(child, LinearLayout.LayoutParams(0, -2, 1f).apply { if (childCount > 0) marginStart = d(7) })
    }
    private fun LinearLayout.toggle(title: String, checked: Boolean) = Switch(this@MainActivity).also {
        it.text = title
        it.isChecked = checked
        it.setTextColor(ink)
        it.textSize = 15f
        it.minHeight = d(48)
        addView(it)
    }
    private fun notifyUser(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    private fun EditText.value() = text.toString().trim()
    private fun EditText.names() = value().split(Regex("[,，、\\s]+")).filter(String::isNotBlank).toSet()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings(this)
        val cfg = runCatching { settings.read() }.getOrElse {
            notifyUser("设置密钥无法读取，请重新填写"); Options()
        }
        val scroll = ScrollView(this).apply { isFillViewport = true }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(d(16), d(23), d(16), d(28))
            isFocusableInTouchMode = true
        }
        scroll.addView(content)
        setContentView(scroll)
        content.label("Steward", 32, ink, true)
        content.label("设备自动化   /   本地控制台", 14, green)
        val head = card()
        val state = head.label("已停止", 22, ink, true)
        val stats = head.label("")
        access = head.label("")
        val latest = head.label("尚无任务", 13, green)
        val controls = head.row()
        val actions = head.row()
        val autonomous = head.toggle("高自治模式", cfg.auto && cfg.ui)
        head.label("同时开启自动执行和界面操作，点「保存并启动」生效。关闭后回到观察模式。", 13)

        val rules = card()
        rules.label("处理范围", 19, ink, true)
        rules.label("仅处理已选应用。观察模式不调用模型或自动回复，仍会保存挂起工单，配对后同步至电脑。工单包含同一会话的消息记录和本次通知中可读取的附件。")
        val apps = rules.field("允许的应用包名", cfg.packages.joinToString(", "), "点下方按钮选择应用")
        rules.row().action("从已安装的应用选择") { chooseApps(apps) }
        val denied = rules.field("忽略的包名", cfg.blocked.joinToString(", "), "多个包名用逗号隔开")
        val limit = rules.field("单笔金额阈值（元）", cfg.limit?.toString().orEmpty(), "留空关闭，超过后挂起")
        val auto = rules.toggle("允许自动执行和回复", cfg.auto)
        val ui = rules.toggle("允许界面操作和回复兜底", cfg.ui)
        val overwrite = rules.toggle("允许覆盖已有聊天草稿", cfg.overwriteDraft)
        val workOnly = rules.toggle("仅在独立工作屏执行界面操作", cfg.workscreenOnly)
        var updatingMode = false
        autonomous.setOnCheckedChangeListener { _, enabled ->
            if (!updatingMode) {
                updatingMode = true
                auto.isChecked = enabled
                ui.isChecked = enabled
                updatingMode = false
            }
        }
        for (child in listOf(auto, ui)) child.setOnCheckedChangeListener { _, _ ->
            if (!updatingMode) {
                updatingMode = true
                autonomous.isChecked = auto.isChecked && ui.isChecked
                updatingMode = false
            }
        }
        rules.label("界面操作还需开启系统无障碍服务。验证码和敏感输入会暂停，停止服务可随时中断。", 13)

        val network = card()
        network.label("模型与电脑", 19, ink, true)
        network.label("启用自动执行并配置 API Key 后，通知与对话上下文可能提交给 DeepSeek。高自治模式还会将未命中技能的文件名及元数据交给模型判断，并可处理授权应用的外部窗口切换，向模型提交精简页面内容。")
        val key = network.field("DeepSeek API Key", cfg.apiKey, "仅保存在本机", true)
        val model = network.field("模型（默认 DeepSeek Flash）", cfg.model)
        val effortLabel = network.label("思考强度（reasoning_effort）", 13, ink, true)
        val effort = Spinner(this, Spinner.MODE_DROPDOWN).apply {
            id = View.generateViewId()
            effortLabel.labelFor = id
            minimumHeight = d(48)
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_item,
                Options.REASONING_EFFORTS).apply {
                    setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                }
            setSelection(Options.REASONING_EFFORTS.indexOf(cfg.reasoningEffort))
        }
        network.addView(effort, LinearLayout.LayoutParams(-1, -2))
        network.label("默认 max。深度思考可能增加等待时间和 API 费用，点「保存并启动」生效。", 13)
        val calls = network.field("每日 API 调用上限（次）", cfg.dailyCallLimit.toString())
            .apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val tokens = network.field("每日 Token 上限", cfg.dailyTokenBudget?.toString().orEmpty(), "留空不限，例如 2000000")
            .apply { inputType = InputType.TYPE_CLASS_NUMBER }
        network.label("按手机本地日期计数，失败的请求也计入调用次数。达到任一上限后，新请求会挂起并转交电脑。已发出的请求仍可能增加 Token 用量。", 13)
        network.label("支持同一私有局域网或 Tailscale。局域网 HTTP 为明文，仅用于可信网络。", 13)
        val local = network.field("手机 IPv4", cfg.phoneIp, "例 192.168.1.6   ·   端口 8787")
        val pc = network.field("电脑 IPv4", cfg.pcIp, "例 192.168.1.10   ·   端口 8788")
        val token = network.field("配对令牌", cfg.token, "与 PcBridge 一致，至少 32 位", true)
        lateinit var autoStartDisplay: Switch
        fun saveAndStart() {
            val amount = limit.value().takeIf { it.isNotEmpty() }?.let {
                it.toDoubleOrNull() ?: throw IllegalArgumentException("请输入正确金额")
            }
            settings.save(Options(apps.names(), denied.names(), auto.isChecked, ui.isChecked,
                key.value(), model.value(), local.value(), pc.value(), token.value(), amount,
                overwriteDraft = overwrite.isChecked, treeUri = settings.treeUri,
                reasoningEffort = effort.selectedItem as String,
                workscreenOnly = workOnly.isChecked, autoStartWorkDisplay = autoStartDisplay.isChecked,
                dailyCallLimit = calls.value().toIntOrNull() ?: throw IllegalArgumentException("每日 API 调用上限须为正整数"),
                dailyTokenBudget = tokens.value().takeIf { it.isNotEmpty() }?.let {
                    it.toLongOrNull() ?: throw IllegalArgumentException("每日 Token 上限须为正整数或留空")
                }))
            if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED)
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
            startForegroundService(Intent(this, StewardService::class.java))
            scroll.smoothScrollTo(0, 0)
        }
        controls.action("保存并启动", true, ::saveAndStart)
        controls.action("停止") {
            stopService(Intent(this, StewardService::class.java))
            preview.setImageDrawable(null)
        }
        actions.action("四条消息演练") {
            StewardService.runtime?.demo()?.also { notifyUser("已投递 4 条模拟消息，请查看下方日志") }
                ?: notifyUser("请先保存并启动")
        }
        actions.action("立即同步") {
            val engine = StewardService.runtime
            if (engine == null) notifyUser("请先启动服务")
            else {
                startService(Intent(this, StewardService::class.java).setAction(StewardService.SYNC))
                notifyUser("已请求同步信箱和检查授权目录")
            }
        }
        network.row().action("保存配置并启动", true, ::saveAndStart)
        network.row().action("选择文件交给本地技能") {
            check(StewardService.runtime != null) { "请先启动服务" }
            val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            startActivityForResult(pick, 559)
        }
        network.label("单文件上限 32 MiB。开启自动执行后，上传或转交技能可以把文件发给配对电脑。高自治模式下，模型明确转交的文件也会随工单上传。", 13)
        val folder = card()
        folder.label("外部文件夹", 19, ink, true)
        folder.label("开启自动执行后监听所选文件夹的直接子文件。首次只记录清单，之后新增或修改的文件会复制到本机 drop。高自治模式会让模型判断未匹配技能的文件是否需要转交电脑。")
        selectedFolder = folder.label("", color = ink)
        showFolder(settings.treeUri)
        val folderStatus = folder.label("", 13, green)
        scope.launch { StewardService.treeInfo.collect { folderStatus.text = it } }
        folder.row().apply {
            action("授权文件夹") {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                }, 560)
            }
            action("取消授权") { changeFolder("") }
        }
        folder.label("如系统不允许选择下载根目录，请选择其中的子文件夹。文件提供者没有发送变更通知时，点顶部「立即同步」检查。", 13)
        val permissions = card()
        permissions.label("系统授权", 19, ink, true)
        permissions.label("如需中文粘贴或输入法兜底，请先在输入法设置中启用并选用「Steward 中文输入」。标准控件直接写入无需切换输入法。", 13)
        permissions.row().apply {
            action("通知使用权") { startActivity(Intent(SystemSettings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
            action("无障碍服务") { startActivity(Intent(SystemSettings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }
        permissions.row().action("输入法设置") { startActivity(Intent(SystemSettings.ACTION_INPUT_METHOD_SETTINGS)) }

        val screen = card()
        screen.label("独立工作屏", 19, ink, true)
        screen.label("前台服务托管工作屏，退出控制台后保持运行。停止服务或点「释放」关闭。未建屏时使用主屏。Shizuku 模式仅向当前工作屏发送启动、点击和滑动。")
        autoStartDisplay = screen.toggle("启动服务时自动建立 Shizuku 工作屏", cfg.autoStartWorkDisplay)
        screen.label("点「保存并启动」生效。仅在 Shizuku 已以 ADB 模式启动并授权时自动建屏。首次授权请点「Shizuku 建屏」。", 13)
        val msg = screen.label("")
        scope.launch {
            StewardService.displayInfo.collect {
                msg.text = it
                if (::preview.isInitialized && StewardService.activeDisplayId() == 0) {
                    preview.setImageDrawable(null)
                    preview.visibility = View.GONE
                }
            }
        }
        val target = screen.field("启动包名", cfg.packages.firstOrNull().orEmpty(), "需包含在允许列表中")
        screen.row().apply {
            action("本地建屏") { workDisplay.start(false) }
            action("Shizuku 建屏") { workDisplay.start(true) }
        }
        screen.row().apply {
            action("打开应用") {
                val id = checkNotNull(workDisplay.id) { "请先创建工作屏" }
                val pkg = target.value()
                scope.launch {
                    runCatching {
                        StewardRuntime.uiLeases.exclusive(id) { UiControl.launch(pkg, null, id) }
                    }.onFailure { msg.text = it.message }
                }
            }
            action("查看画面") {
                scope.launch {
                    runCatching { withContext(Dispatchers.IO) { workDisplay.preview() } }
                        .onSuccess { bmp ->
                            preview.setImageBitmap(bmp)
                            preview.visibility = View.VISIBLE
                        }
                        .onFailure { notifyUser(it.message ?: "暂无可预览画面") }
                }
            }
            action("释放") {
                workDisplay.close()
                preview.setImageDrawable(null)
                preview.visibility = View.GONE
            }
        }
        preview = ImageView(this).apply { adjustViewBounds = true; visibility = View.GONE }
        screen.addView(preview, LinearLayout.LayoutParams(-1, d(280)).apply { topMargin = d(8) })
        screen.row().action("读取工作屏页面指纹") {
            val id = checkNotNull(workDisplay.id) { "请先创建工作屏" }
            val pkg = target.value()
            scope.launch {
                try {
                    val page = StewardRuntime.uiLeases.exclusive(id) { UiControl.snapshot(pkg, id) }
                    val hash = Topology.fingerprint(pkg, page.activity, page.anchors)
                    msg.text = getString(R.string.page_summary, id, hash, page.text)
                    msg.setTextIsSelectable(true)
                } catch (e: Exception) { msg.text = e.message }
            }
        }
        val timeline = card()
        timeline.label("最近任务", 19, ink, true)
        val history = timeline.label("还没有事件。启动后可在顶部运行离线演练。")
        history.setTextIsSelectable(true)
        val ledger = StewardDb.get(this).ledger()
        scope.launch {
            StewardService.info.collect { state.text = it }
        }
        scope.launch {
            combine(ledger.waiting(), ledger.skillCount()) { pending, skills -> "技能 $skills   ·   待同步 $pending" }
                .collect { stats.text = it }
        }
        scope.launch {
            val clock = SimpleDateFormat("HH:mm:ss", Locale.CHINA)
            ledger.recent().collect { events ->
                events.firstOrNull()?.let {
                    latest.text = it.note.ifBlank { "等待合并和处理…" }
                }
                if (events.isNotEmpty()) history.text = events.distinctBy { it.batch.ifBlank { "row${it.id}" } }
                    .joinToString("\n\n") {
                        val status = eventStateLabel(it.state)
                        "${clock.format(Date(it.timestamp))}   $status   ·   ${it.conversation.take(32)}\n${it.note}"
                    }
            }
        }
        content.requestFocus()
    }

    private fun showFolder(value: String) {
        selectedFolder.text = if (value.isBlank()) "未授权" else runCatching {
            DocumentsContract.getTreeDocumentId(Uri.parse(value))
        }.getOrDefault("请重新授权")
    }

    private fun changeFolder(next: String) {
        val settings = Settings(this)
        val previous = settings.treeUri
        if (next.isNotBlank()) {
            val tree = Uri.parse(next)
            require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree))
            contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        settings.treeUri = next
        if (StewardService.runtime != null)
            startService(Intent(this, StewardService::class.java).setAction(StewardService.UPDATE_TREE))
        if (previous.isNotBlank() && previous != next) {
            TreeWatch.forget(applicationContext, previous)
            runCatching {
                contentResolver.releasePersistableUriPermission(Uri.parse(previous), Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        showFolder(next)
    }

    @Deprecated("Framework Activity uses the platform document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        if (requestCode == 560) {
            runCatching { changeFolder(uri.toString()) }
                .onFailure { notifyUser("文件夹未能取得持久读取权限，请选择本机文件夹") }
            return
        }
        if (requestCode != 559) return
        val engine = StewardService.runtime ?: return notifyUser("服务已停止")
        scope.launch {
            try {
                engine.importDocument(uri)
                notifyUser("已导入，请查看最近任务")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notifyUser(e.message?.take(80) ?: "导入失败") }
        }
    }

    private fun chooseApps(field: EditText) {
        val query = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = packageManager.queryIntentActivities(query, 0)
            .map { it.activityInfo.packageName to it.loadLabel(packageManager).toString() }
            .distinctBy { it.first }.filter { Options.selectable(it.first) }.sortedBy { it.second }
        val selected = field.names().toMutableSet()
        AlertDialog.Builder(this).setTitle("允许处理的应用")
            .setMultiChoiceItems(apps.map { "${it.second}\n${it.first}" }.toTypedArray(),
                BooleanArray(apps.size) { apps[it].first in selected }) { _, i, checked ->
                if (checked) selected.add(apps[i].first) else selected.remove(apps[i].first)
            }.setPositiveButton("确定") { _, _ -> field.setText(selected.joinToString(", ")) }
            .setNegativeButton("取消", null).show()
    }

    override fun onResume() {
        super.onResume()
        val enabled = getSystemService(NotificationManager::class.java)
            .isNotificationListenerAccessGranted(ComponentName(this, Messages::class.java))
        access.text = getString(R.string.service_summary, if (enabled) "已开启" else "未开启",
            if (UiControl.connected) "已连接" else "未连接")
    }
    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
