package dev.steward

import android.app.*
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import java.lang.ref.WeakReference
import kotlinx.coroutines.flow.MutableStateFlow

class StewardService : Service() {
    companion object {
        const val STOP = "dev.steward.STOP"
        const val SYNC = "dev.steward.SYNC"
        const val UPDATE_TREE = "dev.steward.UPDATE_TREE"
        @Volatile var runtime: StewardRuntime? = null
            private set
        val info = MutableStateFlow("已停止")
        val displayInfo = MutableStateFlow("启动服务后可创建独立工作屏")
        val treeInfo = MutableStateFlow("目录监听未开启")
        @Volatile private var screenRef = WeakReference<DisplaySession>(null)
        val workDisplay: DisplaySession? get() = screenRef.get()
        fun activeDisplayId(): Int = workDisplay?.id ?: 0
    }

    private lateinit var screen: DisplaySession
    private var watch: TreeWatch? = null

    private fun configureWatch(uri: String) {
        watch?.close()
        watch = null
        val engine = runtime
        if (uri.isBlank() || engine == null || !engine.options.auto) {
            treeInfo.value = if (uri.isNotBlank()) "已授权，自动执行开启后开始监听" else "目录监听未开启"
            return
        }
        watch = TreeWatch(applicationContext, uri, engine::importDocument) { treeInfo.value = it }
            .also { it.start() }
    }

    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { runtime?.sync() }
    }

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel("engine", "自动化运行状态", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), flags)
        val stop = PendingIntent.getService(this, 2, Intent(this, StewardService::class.java).setAction(STOP), flags)
        val notification = Notification.Builder(this, "engine").setSmallIcon(R.drawable.ic_status)
            .setContentTitle("Steward 正在运行").setContentText("仅处理已授权的应用和文件夹，点此管理工作屏")
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止运行", stop).build()).build()
        startForeground(100, notification)
        screen = DisplaySession(applicationContext) { displayInfo.value = it }
        screenRef = WeakReference(screen)
        displayInfo.value = "工作屏未开启，当前使用主屏"
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(network)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            STOP -> { stopSelf(); return START_NOT_STICKY }
            SYNC -> { runtime?.sync(); watch?.rescan() }
            UPDATE_TREE -> {
                if (runtime == null) { stopSelf(); return START_NOT_STICKY }
                configureWatch(Settings(this).treeUri)
            }
            else -> {
                val options = runCatching { Settings(this).read().also { it.validate() } }.getOrNull()
                if (options == null) {
                    info.value = "设置无法读取，请重新保存"
                    stopSelf()
                    return START_NOT_STICKY
                }
                if (options != runtime?.options) {
                    watch?.close()
                    watch = null
                    runtime?.stop()
                    info.value = "正在启动"
                    val next = StewardRuntime(applicationContext, options)
                    runtime = next
                    next.start()
                    configureWatch(options.treeUri)
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network)
        val old = runtime
        runtime = null
        watch?.close()
        watch = null
        treeInfo.value = "目录监听未开启"
        old?.stop()
        screenRef.clear()
        screen.close()
        displayInfo.value = "启动服务后可创建独立工作屏"
        info.value = "已停止"
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}
