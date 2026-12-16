package dev.steward

import android.content.*
import android.app.KeyguardManager
import android.net.Uri
import dev.steward.core.validDeepLink
import java.util.concurrent.TimeUnit
import android.os.Binder
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import androidx.annotation.Keep
import java.nio.ByteBuffer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

internal const val WORK_WIDTH = 1440
internal const val WORK_HEIGHT = 2560

internal object DisplayFlags {
    private const val BASE = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
        DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
    // Android 14 platform flags absent from the public SDK. The system decides whether to grant them.
    private const val SUPPORTS_TOUCH = 1 shl 6
    private const val SHOULD_SHOW_SYSTEM_DECORATIONS = 1 shl 9
    private const val TRUSTED = 1 shl 10
    // Android 14: allow independent focus and local IME so keyboard-driven popups render on the workspace.
    private const val OWN_FOCUS = 1 shl 14
    private const val CORE_ENHANCED = BASE or SUPPORTS_TOUCH or TRUSTED
    private const val DECOR_ENHANCED = CORE_ENHANCED or SHOULD_SHOW_SYSTEM_DECORATIONS

    data class Created<T : Any>(val handle: T, val usedEnhancedFlags: Boolean)

    fun <T : Any> create(verifiedShell: Boolean, sdk: Int = android.os.Build.VERSION.SDK_INT, factory: (Int) -> T?): Created<T> {
        if (verifiedShell) {
            val candidates = if (sdk >= 34) {
                listOf(DECOR_ENHANCED or OWN_FOCUS, CORE_ENHANCED or OWN_FOCUS, CORE_ENHANCED)
            } else {
                listOf(DECOR_ENHANCED, CORE_ENHANCED)
            }
            for (flags in candidates) {
                val enhanced = try {
                    factory(flags)
                } catch (_: SecurityException) {
                    null
                } catch (_: UnsupportedOperationException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                }
                if (enhanced != null) return Created(enhanced, true)
            }
        }
        // A rejected enhanced request gets one ordinary attempt, using the same surface.
        return Created(checkNotNull(factory(BASE)) { "设备未允许创建独立屏幕" }, false)
    }
}

/** Android 14 checks the display manager's Context package against the Binder sender UID.
 * The Shizuku service is constructed with Steward's Context even in the shell process.
 * Only use the OS-owned shell package and never load external package code. */
internal fun shellDisplayContext(context: Context, uid: Int): Context {
    val shell = "com.android.shell"
    check(uid == 2000 && context.packageManager.getPackageUid(shell, 0) == uid) {
        "工作屏进程身份不匹配"
    }
    val owner = context.createPackageContext(shell, 0)
    check(owner.packageName == shell && owner.applicationInfo.uid == uid) { "工作屏上下文身份不匹配" }
    return owner
}

private fun display(context: Context, surface: Surface, verifiedShell: Boolean): DisplayFlags.Created<VirtualDisplay> {
    val manager = context.getSystemService(DisplayManager::class.java)
    return DisplayFlags.create(verifiedShell) { flags ->
        manager.createVirtualDisplay("Steward 工作屏", WORK_WIDTH, WORK_HEIGHT, 240, surface, flags)
    }
}

/** Android's built-in display-aware operations. No shell, script or caller-supplied command. */
internal object WorkScreen {
    private fun requireScreen(current: Int?, display: Int) {
        require(display > 0 && current == display) { "只能操作本次会话的工作屏" }
    }

    fun back(current: Int?, display: Int): List<String> {
        requireScreen(current, display)
        return listOf("/system/bin/input", "-d", display.toString(), "keyevent", "4")
    }

    fun touch(current: Int?, display: Int, x: Int, y: Int, endX: Int, endY: Int): List<String> {
        requireScreen(current, display)
        require(x in 0 until WORK_WIDTH && y in 0 until WORK_HEIGHT && endX in 0 until WORK_WIDTH && endY in 0 until WORK_HEIGHT)
        // Use the display-aware input entry point reported working on MagicOS. Never retry a gesture.
        val prefix = listOf("/system/bin/input", "-d", display.toString())
        return prefix + if (x == endX && y == endY) listOf("tap", "$x", "$y")
            else listOf("swipe", "$x", "$y", "$endX", "$endY", "300")
    }

    fun start(current: Int?, display: Int, component: ComponentName, uri: String?): List<String> {
        requireScreen(current, display)
        require(Options.selectable(component.packageName))
        require(uri == null || validDeepLink(uri))
        val prefix = listOf("/system/bin/cmd", "activity", "start-activity", "--display", "$display",
            "-n", component.flattenToString())
        return prefix + if (uri == null)
            listOf("-a", Intent.ACTION_MAIN, "-c", Intent.CATEGORY_LAUNCHER)
        else listOf("-a", Intent.ACTION_VIEW, "-c", Intent.CATEGORY_BROWSABLE, "-d", uri)
    }
}

@Keep
class DisplayWorker @Keep constructor(private val context: Context) : IDisplaySession.Stub() {
    private var active: DisplayFlags.Created<VirtualDisplay>? = null

    private fun verifyCaller() {
        check(Process.myUid() == 2000) { "仅支持 Shizuku 的 ADB 模式" }
        check(context.packageManager.getPackageUid("dev.steward", 0) == Binder.getCallingUid())
    }
    private fun currentScreen(): Int {
        verifyCaller()
        check(!context.getSystemService(KeyguardManager::class.java).isKeyguardLocked)
        return checkNotNull(active?.handle?.display?.takeIf { it.isValid }).displayId
    }

    // Child argv is a fixed Android system service and typed parameters, never a command line.
    // Reject ambiguous completion. A second input could double-send a message.
    private fun submit(args: List<String>) {
        val job = ProcessBuilder(args).redirectErrorStream(true).start()
        try {
            job.outputStream.close()
            check(job.waitFor(3, TimeUnit.SECONDS)) { "工作屏操作超时" }
            val status = job.inputStream.bufferedReader().use { it.readText() }
            check(job.exitValue() == 0 && !status.contains("Error:", true) &&
                !status.contains("Exception", true) && !status.contains("Security denial", true)) {
                "系统拒绝工作屏操作"
            }
        } finally {
            if (job.isAlive) job.destroyForcibly()
            job.inputStream.close()
            job.errorStream.close()
        }
    }

    private fun enableLocalIme(displayId: Int) {
        runCatching {
            val wmg = Class.forName("android.view.WindowManagerGlobal")
            val wm = wmg.getMethod("getWindowManagerService").invoke(null) ?: return
            // WindowManager.DISPLAY_IME_POLICY_LOCAL = 0
            wm.javaClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(wm, displayId, 0)
        }
    }

    @Synchronized override fun create(output: Surface): Int {
        return try {
            verifyCaller()
            release()
            // verifyCaller() above must run against the incoming app UID.
            val identity = Binder.clearCallingIdentity()
            try {
                val owner = shellDisplayContext(context, Process.myUid())
                val created = display(owner, output, verifiedShell = true)
                active = created
                val displayId = created.handle.display.displayId
                if (displayId > 0) enableLocalIme(displayId)
                displayId
            } finally {
                Binder.restoreCallingIdentity(identity)
            }
        } finally { output.release() }
    }

    @Synchronized override fun usedEnhancedFlags(): Boolean {
        verifyCaller()
        return checkNotNull(active).usedEnhancedFlags
    }

    @Synchronized override fun openOnSession(app: ComponentName, uri: String?, displayId: Int) {
        val screen = currentScreen()
        val manager = context.packageManager
        val pkg = app.packageName
        val resolved = if (uri == null) manager.getLaunchIntentForPackage(pkg)?.component
        else {
            require(validDeepLink(uri))
            Intent(Intent.ACTION_VIEW, Uri.parse(uri)).addCategory(Intent.CATEGORY_BROWSABLE)
                .setPackage(pkg).resolveActivity(manager)
        }
        check(resolved == app)
        val info = manager.getActivityInfo(app, 0)
        check(info.exported && info.enabled && info.permission.isNullOrEmpty())
        submit(WorkScreen.start(screen, displayId, app, uri))
    }

    @Synchronized override fun touchOnSession(displayId: Int, x: Int, y: Int, toX: Int, toY: Int) {
        submit(WorkScreen.touch(currentScreen(), displayId, x, y, toX, toY))
    }

    @Synchronized override fun backOnSession(displayId: Int) {
        submit(WorkScreen.back(currentScreen(), displayId))
    }

    @Synchronized override fun release() { active?.handle?.release(); active = null }
    override fun destroy() { release(); kotlin.system.exitProcess(0) }
}

/** Owned by the foreground service. Preview bitmaps are created only on explicit request. */
class DisplaySession(private val app: Context, private val status: (String) -> Unit) : AutoCloseable {
    private var reader: ImageReader? = null
    private var frameThread: android.os.HandlerThread? = null
    private var local: VirtualDisplay? = null
    @Volatile private var remote: IDisplaySession? = null
    private var connection: ServiceConnection? = null
    private var pending = false
    private var last: Image? = null
    private var receivedAtMs = 0L
    private val readyLock = Any()
    private var readySignal: CompletableDeferred<Unit>? = null
    private val args = Shizuku.UserServiceArgs(ComponentName(app, DisplayWorker::class.java))
        .daemon(false).processNameSuffix("display").version(8)
    @Volatile var id: Int? = null
        private set

    private fun beginReady() = synchronized(readyLock) {
        readySignal?.complete(Unit)
        CompletableDeferred<Unit>().also { readySignal = it }
    }

    private fun completeReady() = synchronized(readyLock) {
        readySignal?.complete(Unit)
        readySignal = null
    }

    internal suspend fun awaitReady(timeoutMs: Long = 3_000L) {
        if (id != null) return
        val signal = synchronized(readyLock) { readySignal } ?: return
        withTimeoutOrNull(timeoutMs) { signal.await() }
    }

    private val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == 281 && pending) {
            pending = false
            if (result == PackageManager.PERMISSION_GRANTED) start(true) else status("未授予 Shizuku 权限")
        }
    }
    private fun newConnection() = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            if (connection !== this) return
            val worker = IDisplaySession.Stub.asInterface(service)
            remote = worker
            runCatching {
                val createdId = worker.create(checkNotNull(reader).surface)
                check(createdId > 0)
                val enhanced = worker.usedEnhancedFlags()
                id = createdId
                enhanced
            }
                .onSuccess { enhanced ->
                    val mode = if (enhanced) "已请求触控与可信标志" else "已回退公共标志"
                    status("Shizuku 工作屏 #$id · 1440 × 2560 · $mode · 触控待验证")
                    completeReady()
                }
                .onFailure { error ->
                    close()
                    val issue = when (error) {
                        is SecurityException -> "系统拒绝建屏权限或身份"
                        is android.os.RemoteException -> "远端服务通信失败"
                        is IllegalStateException -> "系统未提供可用的工作屏或进程身份不符"
                        else -> "系统未能创建远端工作屏"
                    }
                    status("$issue（${error.javaClass.simpleName}），可试本地工作屏")
                }
        }
        override fun onServiceDisconnected(name: ComponentName) {
            if (connection === this) { close(); status("工作屏连接已断开") }
        }
    }

    fun start(useShizuku: Boolean, requestPermission: Boolean = true) {
        // An automatic restart must not replace a live display or interrupt a manual authorization.
        if (!requestPermission && (id != null || connection != null || pending)) return
        close()
        try {
            if (useShizuku) {
                check(Shizuku.pingBinder() && Shizuku.getUid() == 2000) { "请先启动 Shizuku（ADB 模式）" }
                if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                    if (!requestPermission) {
                        status("未授予 Shizuku 权限，已跳过自动建屏")
                        return
                    }
                    pending = true
                    Shizuku.addRequestPermissionResultListener(permission)
                    Shizuku.requestPermission(281)
                    return
                }
            }
            val output = ImageReader.newInstance(WORK_WIDTH, WORK_HEIGHT, PixelFormat.RGBA_8888, 3)
            reader = output
            val thread = android.os.HandlerThread("steward-frames").apply { start() }
            frameThread = thread
            output.setOnImageAvailableListener(::refreshFrame, android.os.Handler(thread.looper))
            if (useShizuku) {
                val binding = newConnection()
                connection = binding
                beginReady()
                status("正在连接 Shizuku…")
                Shizuku.bindUserService(args, binding)
            } else {
                local = display(app, output.surface, verifiedShell = false).handle
                id = local!!.display.displayId
                status("本地工作屏 #$id · 1440 × 2560")
            }
        } catch (e: Exception) {
            close()
            status(e.message?.take(90) ?: "无法创建工作屏")
        }
    }

    internal fun launchIfRemote(intent: Intent, displayId: Int): Boolean {
        check(id == displayId && displayId > 0)
        val worker = remote ?: return false
        val pkg = requireNotNull(intent.component).packageName
        check(intent.`package` == pkg && StewardService.runtime?.options?.accepts(pkg) == true)
        worker.openOnSession(requireNotNull(intent.component), intent.dataString, displayId)
        return true
    }

    internal fun touchIfRemote(pkg: String, displayId: Int, x: Int, y: Int, toX: Int, toY: Int): Boolean {
        check(id == displayId && displayId > 0)
        val worker = remote ?: return false
        val opts = checkNotNull(StewardService.runtime).options
        check(opts.auto && opts.ui && opts.accepts(pkg))
        worker.touchOnSession(displayId, x, y, toX, toY)
        return true
    }

    /** False is only a local display. Never retry a failed Binder call through another input path. */
    internal fun backIfRemote(pkg: String, displayId: Int): Boolean {
        check(displayId > 0 && id == displayId && StewardService.workDisplay === this)
        val worker = remote ?: return false
        val opts = checkNotNull(StewardService.runtime).options
        check(opts.auto && opts.ui && opts.accepts(pkg))
        if (!Shizuku.pingBinder() || Shizuku.getUid() != 2000 ||
            Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
        ) throw SecurityException("Shizuku 授权已失效")
        check(id == displayId && remote === worker)
        worker.backOnSession(displayId)
        return true
    }

    @Synchronized private fun refreshFrame(source: ImageReader) {
        if (reader !== source) return // A callback from the previous display can still be queued.
        val next = source.acquireLatestImage() ?: return
        last?.close()
        last = next
        receivedAtMs = SystemClock.elapsedRealtime()
    }

    /** A caller-owned copy. A static app need not produce another frame while the model is thinking. */
    @Synchronized internal fun visionFrame(expectedId: Int, notBeforeMs: Long = 0L): Bitmap? {
        if (expectedId <= 0 || expectedId != id || StewardService.workDisplay !== this) return null
        val source = reader ?: return null
        val screen = app.getSystemService(DisplayManager::class.java).getDisplay(expectedId) ?: return null
        val keyguard = app.getSystemService(KeyguardManager::class.java)
        if (!screen.isValid || keyguard.isKeyguardLocked || remote?.asBinder()?.isBinderAlive == false) return null
        refreshFrame(source)
        val frame = last ?: return null
        // Allow up to 1500ms skew when SurfaceFlinger renders a static page just before
        // AccessibilityService dispatches TYPE_WINDOW_STATE_CHANGED.
        if (receivedAtMs + 1_500L < notBeforeMs || frame.width != WORK_WIDTH || frame.height != WORK_HEIGHT ||
            frame.format != PixelFormat.RGBA_8888) return null
        val image = frame.sample(Rect(0, 0, WORK_WIDTH, WORK_HEIGHT), 2)
        if (expectedId != id || StewardService.workDisplay !== this || !screen.isValid || keyguard.isKeyguardLocked) {
            image.recycle()
            return null
        }
        return image
    }

    @Synchronized fun preview(area: Rect = Rect(0, 0, WORK_WIDTH, WORK_HEIGHT)): Bitmap {
        val frame = checkNotNull(last) { "还没有可预览的画面" }
        return frame.sample(area, maxOf(1, area.width() / 480))
    }

    private fun Image.sample(area: Rect, scale: Int): Bitmap {
        val plane = planes[0]
        return sampleRgba(plane.buffer, plane.rowStride, plane.pixelStride, area, scale)
    }

    @Synchronized override fun close() {
        id = null
        pending = false
        completeReady()
        Shizuku.removeRequestPermissionResultListener(permission)
        val unbind = connection
        connection = null
        runCatching { remote?.release() }
        if (unbind != null) runCatching { Shizuku.unbindUserService(args, unbind, true) }
        remote = null
        local?.release()
        local = null
        last?.close()
        last = null
        receivedAtMs = 0L
        reader?.close()
        reader = null
        frameThread?.quitSafely()
        frameThread = null
        status("工作屏已释放，当前使用主屏")
    }
}

/** Copy only sampled rows. A 720x1280 copy needs a 90 KiB stripe, no full-size intermediate bitmap. */
internal fun sampleRgba(buffer: ByteBuffer, rowStride: Int, pixelStride: Int, area: Rect, scale: Int): Bitmap {
    require(!area.isEmpty && Rect(0, 0, WORK_WIDTH, WORK_HEIGHT).contains(area) && scale in 1..area.width())
    require(pixelStride >= 4 && rowStride >= area.right.toLong() * pixelStride)
    val width = area.width() / scale
    val height = maxOf(1, area.height() / scale)
    val lastRow = area.top + (height - 1) * scale
    val lastColumn = area.left + (width - 1) * scale
    require(lastRow.toLong() * rowStride + lastColumn.toLong() * pixelStride + 3 <= buffer.remaining())
    val bytes = buffer.duplicate()
    val start = bytes.position() + area.top * rowStride + area.left * pixelStride
    val row = ByteArray((width - 1) * scale * pixelStride + 3)
    val stripeHeight = minOf(32, height)
    val pixels = IntArray(width * stripeHeight)
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    for (top in 0 until height step stripeHeight) {
        val count = minOf(stripeHeight, height - top)
        for (y in 0 until count) {
            bytes.position(start + (top + y) * scale * rowStride)
            bytes.get(row)
            var offset = 0
            for (x in 0 until width) {
                pixels[y * width + x] = android.graphics.Color.rgb(
                    row[offset].toInt() and 255, row[offset + 1].toInt() and 255, row[offset + 2].toInt() and 255)
                offset += pixelStride * scale
            }
        }
        bitmap.setPixels(pixels, 0, width, 0, top, width, count)
    }
    return bitmap
}
