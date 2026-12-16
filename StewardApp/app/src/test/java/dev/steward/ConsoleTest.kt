package dev.steward


import android.content.Context
import android.content.Intent
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ConsoleTest {
    @After fun closeRoomForThisSimulatedApplication() {
        StewardDb.get(RuntimeEnvironment.getApplication()).close()
    }

    private fun descendants(v: View): List<View> = listOf(v) +
        if (v is ViewGroup) (0 until v.childCount).flatMap { descendants(v.getChildAt(it)) } else emptyList()

    @Test fun consoleOpensWithObservationDefaultsAndExplicitControls() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val views = descendants(controller.get().window.decorView)
            assertTrue(views.filterIsInstance<TextView>().any { it.text.toString() == "Steward" })
            val controls = views.filterIsInstance<Button>().map { it.text.toString() }
            assertTrue(controls.containsAll(listOf("保存并启动", "停止", "四条消息演练", "立即同步")))
            val switches = views.filterIsInstance<Switch>()
            assertEquals(6, switches.size)
            assertTrue(switches.none { it.isChecked })
            assertEquals(0, controller.get().window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE)
            val masks = views.filterIsInstance<EditText>().count {
                it.transformationMethod is android.text.method.PasswordTransformationMethod
            }
            assertEquals(2, masks)
            val master = switches.single { it.text == "高自治模式" }
            master.performClick()
            assertTrue(switches.single { it.text == "允许自动执行和回复" }.isChecked)
            assertTrue(switches.single { it.text == "允许界面操作和回复兜底" }.isChecked)
            assertFalse(switches.single { it.text == "允许覆盖已有聊天草稿" }.isChecked)
            assertFalse(switches.single { it.text == "仅在独立工作屏执行界面操作" }.isChecked)
            assertFalse(switches.single { it.text == "启动服务时自动建立 Shizuku 工作屏" }.isChecked)
            master.performClick()
            assertTrue(switches.none { it.isChecked })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun dailyLimitsAndDisplayAutostartAreExplicitAndPersistAcrossReopen() {
        val app = RuntimeEnvironment.getApplication()
        val settings = Settings(app)
        val legacy = settings.read()
        assertFalse(legacy.autoStartWorkDisplay)
        assertEquals(300, legacy.dailyCallLimit)
        assertNull(legacy.dailyTokenBudget)
        for (bad in listOf(legacy.copy(dailyCallLimit = 0), legacy.copy(dailyCallLimit = -1),
            legacy.copy(dailyTokenBudget = 0L), legacy.copy(dailyTokenBudget = -1L))) {
            assertThrows(IllegalArgumentException::class.java) { settings.save(bad) }
        }
        val custom = legacy.copy(autoStartWorkDisplay = true, dailyCallLimit = 15, dailyTokenBudget = 3_000_000_000L)
        repeat(2) { visit ->
            val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
            try {
                val views = descendants(activity.get().window.decorView)
                val auto = views.filterIsInstance<Switch>().single { it.text == "启动服务时自动建立 Shizuku 工作屏" }
                val (calls, tokens) = views.filterIsInstance<EditText>().filter { it.inputType == InputType.TYPE_CLASS_NUMBER }
                val save = views.filterIsInstance<Button>().single { it.text == "保存并启动" }
                if (visit == 0) {
                    assertEquals("300", calls.text.toString())
                    assertEquals("", tokens.text.toString())
                    auto.performClick()
                    calls.setText("15")
                    tokens.setText("3000000000")
                    save.performClick()
                    assertEquals(custom, settings.read())
                } else {
                    assertTrue(auto.isChecked)
                    assertEquals("15", calls.text.toString())
                    assertEquals("3000000000", tokens.text.toString())
                    tokens.setText("")
                    save.performClick()
                    assertEquals(custom.copy(dailyTokenBudget = null), settings.read())
                }
            } finally { activity.pause().stop().destroy() }
        }
    }

    @Test fun serviceAutostartWithoutShizukuIsSilentAndDoesNotReplaceALiveDisplay() {
        val app = RuntimeEnvironment.getApplication()
        val options = Options(autoStartWorkDisplay = true)
        Settings(app).save(options)
        val service = Robolectric.buildService(StewardService::class.java).create()
        try {
            val intent = Intent(app, StewardService::class.java)
            service.get().onStartCommand(intent, 0, 1)
            assertEquals(options, StewardService.runtime?.options)
            assertEquals(0, StewardService.activeDisplayId())
            assertTrue(StewardService.displayInfo.value.contains("Shizuku"))
            val screen = checkNotNull(StewardService.workDisplay)
            screen.start(false)
            val id = checkNotNull(screen.id)
            Settings(app).save(options.copy(dailyCallLimit = 99))
            service.get().onStartCommand(intent, 0, 2)
            assertEquals(id, StewardService.activeDisplayId())
        } finally { service.destroy() }
    }

    @Test fun productionRuntimeRecoversInterruptedActionsAndMergesTheOfflineDemo() {
        val app = RuntimeEnvironment.getApplication()
        val dao = StewardDb.get(app).ledger()
        val engine = StewardRuntime(app, Options(packages = setOf("com.example.im")))
        try {
            runBlocking(Dispatchers.IO) {
                val id = dao.insert(Event(dedup = "crashed", packageName = "com.example.im", conversation = "Alice",
                    text = "test", timestamp = 1L, key = "k", kind = "NOTIFICATION"))
                assertTrue(dao.claim(listOf(id), "t_crash", "test"))
                engine.start()
                engine.demo()
                val rows = withTimeout(15_000) {
                    dao.recent().first { rows ->
                        rows.count { it.kind == "DEMO" && it.state == "DONE" } == 4 &&
                            rows.any { it.id == id && it.state == "PARKED" }
                    }
                }
                val demo = rows.filter { it.kind == "DEMO" }
                assertEquals(1, demo.map { it.batch }.distinct().size)
                assertTrue(demo.all { "演练合并 4 条" in it.note })
                assertTrue(rows.single { it.id == id }.note.startsWith("INTERRUPTED"))
                assertEquals("t_crash", dao.transfers().single().taskId)
            }
        } finally { engine.stop() }
    }
    @Test fun foregroundSessionSurvivesActivityUntilTheServiceIsDestroyed() {
        val service = Robolectric.buildService(StewardService::class.java).create()
        val session = checkNotNull(StewardService.workDisplay)
        try {
            assertEquals(0, StewardService.activeDisplayId())
            val activity = Robolectric.buildActivity(MainActivity::class.java).setup()
            try {
                session.start(false)
                assertTrue(StewardService.displayInfo.value, StewardService.activeDisplayId() > 0)
            } finally { activity.pause().stop().destroy() }
            assertSame(session, StewardService.workDisplay)
            assertEquals(session.id, StewardService.activeDisplayId())
            assertTrue(StewardService.activeDisplayId() > 0)
        } finally { service.destroy() }
        assertNull(session.id)
        assertNull(StewardService.workDisplay)
        assertEquals(0, StewardService.activeDisplayId())
    }

    @Test fun flashIsTheDefaultAndSettingsKeepCustomModelAndFolder() {
        val app = RuntimeEnvironment.getApplication()
        val settings = Settings(app)
        assertEquals("deepseek-flash", settings.read().model)
        val chosen = Options(model = "deepseek-v4-pro", treeUri = "content://example/tree/reports", overwriteDraft = true)
        settings.save(chosen)
        assertEquals(chosen, Settings(app).read())
        assertEquals("deepseek-flash", Options().model)
    }

    @Test fun previousSettingsGainMaxAndOnlySupportedEffortsCanBeSaved() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("steward", Context.MODE_PRIVATE)
        val packages = setOf("com.example.im")
        prefs.edit().putStringSet("apps", packages).putString("model", "deepseek-flash")
            .putBoolean("auto", true).putString("treeUri", "content://example/tree/work").apply()
        val legacy = Options(packages = packages, auto = true, treeUri = "content://example/tree/work")
        val settings = Settings(app)
        assertEquals("max", legacy.reasoningEffort)
        assertEquals(legacy, settings.read())
        for (level in listOf("max", "high", "low")) {
            val chosen = legacy.copy(reasoningEffort = level)
            settings.save(chosen)
            assertEquals(chosen, Settings(app).read())
        }
        for (invalid in listOf("", "medium", "MAX", "high ")) {
            assertThrows(IllegalArgumentException::class.java) { settings.save(legacy.copy(reasoningEffort = invalid)) }
            assertEquals("low", settings.read().reasoningEffort)
        }
        prefs.edit().putString("reasoningEffort", "invalid").apply()
        assertEquals(legacy, settings.read())
    }

    @Test fun reasoningPickerDefaultsToMaxSavesSelectionAndRestoresItOnReopen() {
        val app = RuntimeEnvironment.getApplication()
        val first = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val views = descendants(first.get().window.decorView)
            val picker = views.filterIsInstance<Spinner>().single()
            val label = views.filterIsInstance<TextView>().single { it.text.toString() == "思考强度（reasoning_effort）" }
            assertEquals(picker.id, label.labelFor)
            assertEquals(listOf("max", "high", "low"), (0 until picker.count).map { picker.getItemAtPosition(it) })
            assertEquals("max", picker.selectedItem)
            picker.setSelection(1)
            views.filterIsInstance<Button>().single { it.text == "保存并启动" }.performClick()
            assertEquals("high", Settings(app).read().reasoningEffort)
        } finally { first.pause().stop().destroy() }
        val reopened = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            val picker = descendants(reopened.get().window.decorView).filterIsInstance<Spinner>().single()
            assertEquals("high", picker.selectedItem)
        } finally { reopened.pause().stop().destroy() }
    }

    @Test fun eventStateLabelCoversAllV04StatesWithoutFallingBackToFailed() {
        val expected = mapOf(
            "DONE" to "完成",
            "PENDING_SYNC" to "待传电脑",
            "PARKED" to "挂起",
            "QUEUED" to "等待",
            "RUNNING" to "执行中",
            "WAITING_REPLY" to "等回复",
            "WAITING_USER" to "等验证",
            "SCHEDULED" to "已定时",
            "CANCELLED" to "已取消",
            "UNKNOWN" to "失败"
        )
        for ((state, label) in expected) {
            assertEquals(state, label, eventStateLabel(state))
        }
    }
}
