package dev.steward

import androidx.room.Room
import dev.steward.core.Command
import dev.steward.core.Schedule
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TaskEventsTest {
    private val pkg = "com.example.notes"
    private val options = Options(packages = setOf(pkg), apiKey = "private-test-key")
    private val armed = CopyOnWriteArrayList<TaskRun>()
    private val disarmed = CopyOnWriteArrayList<TaskRun>()
    private val dismissed = CopyOnWriteArrayList<TaskRun>()
    private val effects = object : WakeEffects {
        override fun arm(run: TaskRun) { armed.add(run) }
        override fun disarm(run: TaskRun) { disarmed.add(run) }
        override fun dismiss(run: TaskRun) { dismissed.add(run) }
    }
    private var now = Instant.parse("2026-06-11T01:00:00Z").toEpochMilli()
    private lateinit var store: StewardDb
    private lateinit var db: Ledger
    private lateinit var events: TaskEvents

    @Before fun open() {
        store = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), StewardDb::class.java).build()
        db = store.ledger()
        events = TaskEvents(store, effects) { now }
    }

    @After fun close() { store.close() }

    private fun once(id: String, rule: String) = Command(id, pkg, "技术笔记", "AGENT_TASK",
        reply_text = "核对热点并汇报", auto_execute = true, max_episodes = 2, allow_wait = true,
        schedule = Schedule(kind = "ONCE", run_at_epoch_ms = now + 30_000, schedule_id = rule))

    private fun cancel(id: String, rule: String) = Command(id, pkg, "技术笔记", "AGENT_TASK",
        schedule_id = rule, schedule = Schedule(enabled = false))

    private suspend fun waitFor(id: String, status: String = "WAITING_USER", delay: Long = 60_000): TaskRun {
        val run = TaskRun(id, source = pkg, kind = "COMMAND", status = status, episode = 2, maxEpisodes = 3,
            totalSteps = 19, scratchpad = "保留的笔记", episodeSummary = "已完成第一阶段",
            wakePkg = pkg, wakeConversation = "小林", wakeAtMs = now + delay, createdAt = now, updatedAt = now)
        db.insert(Event(dedup = "source-$id", packageName = pkg, conversation = "研究", text = "核对资料",
            timestamp = now, key = id, kind = "COMMAND", state = "RUNNING", batch = id))
        db.saveWait(run)
        return run
    }

    @Test fun onceIsIdempotentAndConcurrentWorkersCreateOnlyOneDurableOccurrence() = runBlocking(Dispatchers.IO) {
        val command = once("cmd_once", "once").copy(reply_text = "请汇报 " + options.apiKey)
        assertTrue(events.register(command, options))
        val rule = checkNotNull(db.runById("rule_once"))
        assertEquals(2, rule.maxEpisodes)
        assertFalse(rule.scheduleSpec.contains(options.apiKey))
        assertTrue(events.register(command, options))
        assertFalse(events.register(command.copy(reply_text = "改写后的指令"), options))
        assertFalse(events.register(command.copy(cmd_id = "other_cmd"), options))
        assertEquals(1, db.eventsForBatch(rule.taskId).size)
        assertTrue(armed.isNotEmpty() && armed.all { it == rule })
        assertNull(events.due(rule.taskId, rule.wakeAtMs))
        now = rule.wakeAtMs + 30_000
        val claims = List(6) { async { events.due(rule.taskId, rule.wakeAtMs) } }.awaitAll().filterNotNull()
        val occurrence = (claims.single() as DispatchWake.Occurrence).event
        assertEquals(occurrence, db.pending().single())
        val restored = wire.decodeFromString<Command>(occurrence.text)
        assertTrue(restored.allow_wait)
        assertEquals(2, restored.max_episodes)
        assertEquals("DONE", db.runById(rule.taskId)?.status)
        assertEquals("DONE", db.eventsForBatch(rule.taskId).single().state)
        val previousArms = armed.size
        assertTrue(events.register(command, options))
        assertEquals(previousArms, armed.size)
        assertNull(events.due(rule.taskId, rule.wakeAtMs))
    }

    @Test fun cancellationIsScopedIdempotentAndWinsEvenIfItArrivesBeforeRegistration() = runBlocking(Dispatchers.IO) {
        val command = once("cmd_x", "x")
        val stop = cancel("cancel_x", "x")
        assertTrue(events.register(command, options))
        val original = armed.single()
        assertFalse(events.register(stop.copy(target_app = "com.example.other"), options))
        assertEquals("SCHEDULED", db.runById(original.taskId)?.status)
        assertTrue(events.register(stop, options))
        assertTrue(events.register(stop, options))
        assertTrue(events.register(command, options))
        assertEquals(listOf(original), disarmed.toList())
        assertEquals(listOf(original), armed.toList())
        assertTrue(db.eventsForBatch(original.taskId).all { it.state == "CANCELLED" })
        assertEquals("CANCELLED", db.runById(original.taskId)?.status)
        assertTrue(events.register(cancel("cancel_y", "y"), options))
        assertFalse(events.register(once("late_y", "y"), options))
        assertEquals("CANCELLED", db.runById("rule_y")?.status)
        db.prune(now + 60_000)
        assertFalse(events.register(once("stale_y", "y"), options))
        now = original.wakeAtMs + 1
        assertNull(events.due(original.taskId, original.wakeAtMs))
        events.recover()
        assertTrue(db.pending().isEmpty())
        assertEquals(1, armed.size)
    }

    @Test fun lateDailyDeliverySkipsMissedDaysAndArmsOneNewOccurrenceWithoutCatchUpBurst() =
        runBlocking(Dispatchers.IO) {
            val day = 86_400_000L
            val minGap = 12 * 3_600_000L
            val daily = once("cmd_daily", "daily").copy(
                schedule = Schedule("DAILY", daily_hhmm = "08:30", schedule_id = "daily"))
            assertTrue(events.register(daily, options))
            val first = armed.single()
            assertEquals(LocalTime.of(8, 30),
                Instant.ofEpochMilli(first.wakeAtMs).atZone(ZoneId.systemDefault()).toLocalTime())
            now = first.wakeAtMs + 3 * day + 4 * 3_600_000L
            val event1 = (events.due(first.taskId, first.wakeAtMs) as DispatchWake.Occurrence).event
            assertEquals(1, db.pending().size)
            assertEquals(2, armed.size)
            val second = armed.last()
            assertEquals(second, db.runById(first.taskId))
            assertTrue(second.wakeAtMs >= now + minGap)
            assertEquals(LocalTime.of(8, 30),
                Instant.ofEpochMilli(second.wakeAtMs).atZone(ZoneId.systemDefault()).toLocalTime())
            assertNull(events.due(first.taskId, first.wakeAtMs))
            assertNull(events.due(first.taskId, second.wakeAtMs))
            now = second.wakeAtMs
            val event2 = (events.due(second.taskId, second.wakeAtMs) as DispatchWake.Occurrence).event
            assertNotEquals(event1.id, event2.id)
            assertNotEquals(event1.dedup, event2.dedup)
            assertEquals(2, db.pending().size)
            assertEquals(3, armed.size)
            assertTrue(armed.last().wakeAtMs >= now + minGap)
        }

    @Test fun workManagerJitterKeepsNextDayAtExactMinuteWhileSevereOvernightDelayPreventsCatchUp() {
        val zone = ZoneId.of("Asia/Shanghai")
        val first = LocalDateTime.parse("2026-12-16T08:30").atZone(zone).toInstant().toEpochMilli()
        val expectedTomorrow = LocalDateTime.parse("2026-12-17T08:30").atZone(zone).toInstant().toEpochMilli()
        // Normal WorkManager jitter (seconds to hours) must still fire tomorrow at 08:30 with zero drift.
        for (delay in listOf(1_050L, 65_000L, 25 * 60_000L, 4 * 3_600_000L)) {
            val next = nextDaily("08:30", first + delay, first + delay, zone)
            assertEquals(expectedTomorrow, next)
        }
        // An overnight delay waking 3 hours before today's 08:30 skips today's 08:30 to prevent a catch-up burst.
        val lateOvernight = LocalDateTime.parse("2026-12-17T05:30").atZone(zone).toInstant().toEpochMilli()
        val expectedDayAfter = LocalDateTime.parse("2026-12-18T08:30").atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedDayAfter, nextDaily("08:30", lateOvernight, lateOvernight, zone))
    }

    @Test fun localScheduleRunsNextDayAtTargetMinuteAcrossDaylightSavingTransitions() {
        val zone = ZoneId.of("America/New_York")
        val springBefore = LocalDateTime.parse("2026-03-07T08:30").atZone(zone).toInstant().toEpochMilli()
        val springAfter = LocalDateTime.parse("2026-03-08T08:30").atZone(zone).toInstant().toEpochMilli()
        assertEquals(springAfter, nextDaily("08:30", springBefore, springBefore, zone))
        val fallBefore = LocalDateTime.parse("2026-10-31T08:30").atZone(zone).toInstant().toEpochMilli()
        val fallAfter = LocalDateTime.parse("2026-11-01T08:30").atZone(zone).toInstant().toEpochMilli()
        assertEquals(fallAfter, nextDaily("08:30", fallBefore, fallBefore, zone))
    }

    @Test fun mixedNotificationBatchConsumesOnlyTheMatchingPostCheckpointReply() = runBlocking(Dispatchers.IO) {
        val waiting = waitFor("waiting", "WAITING_REPLY")
        suspend fun incoming(value: String, chat: String = "小林", ts: Long = now, source: String = pkg): dev.steward.core.Signal {
            val event = Event(dedup = value, packageName = source, conversation = chat, text = value,
                timestamp = ts, key = "im", kind = "NOTIFICATION")
            return event.copy(id = db.insert(event)).signal()
        }
        now += 50
        val old = incoming("较早的消息", ts = now - 100)
        val otp = incoming("验证码 885731")
        val echo = incoming("原样回显")
        db.remember(Memory(echo.memoryKey, echo.text, now))
        for (row in listOf(old, otp, echo, incoming("不同会话", "小明"), incoming("其他应用", source = "com.example.other"))) {
            assertNull(events.reply(listOf(row), options))
        }
        val actual = incoming("到货了")
        val result = checkNotNull(events.reply(listOf(old, otp, echo, actual), options))
        assertEquals(listOf(actual), result.consumed)
        val run = (result.wake as DispatchWake.Resume).run
        assertTrue(run.wakeEvent.contains("到货了"))
        for (row in listOf(otp, echo, old)) {
            assertFalse(run.wakeEvent.contains(row.text))
            assertEquals("QUEUED", db.duplicate(row.text)?.state)
        }
        assertEquals("DONE", db.duplicate(actual.text)?.state)
        assertEquals(listOf(waiting), disarmed.toList())
        assertNull(events.reply(listOf(actual), options))
        now = waiting.wakeAtMs
        assertNull(events.due(waiting.taskId, now))
    }

    @Test fun staleButtonsDoNothingAndOnlyOneConcurrentResumeCanClaimTheCheckpoint() = runBlocking(Dispatchers.IO) {
        val run = waitFor("human")
        assertEquals("WAITING_USER", db.eventsForBatch(run.taskId).single().state)
        assertNull(events.human(run.taskId, run.wakeAtMs - 1, true))
        assertNull(events.due(run.taskId, now - 1))
        assertTrue(disarmed.isEmpty())
        now += 1_000
        val winners = List(6) { async { events.human(run.taskId, run.wakeAtMs, true) } }.awaitAll().filterNotNull()
        val resumed = (winners.single() as DispatchWake.Resume).run
        assertEquals(run.copy(status = "RESUMING", updatedAt = now, wakeEvent = USER_VERIFIED), resumed)
        assertEquals(resumed, db.runById(run.taskId))
        assertEquals("RUNNING", db.eventsForBatch(run.taskId).single().state)
        assertEquals(listOf(run), disarmed.toList())
        assertNull(events.human(run.taskId, run.wakeAtMs, false))
        assertEquals(0, db.beginResume(run.taskId, resumed.updatedAt - 1))
        val claims = List(4) { async { db.beginResume(run.taskId, resumed.updatedAt) } }.awaitAll()
        assertEquals(1, claims.sum())
        assertEquals("RUNNING", db.runById(run.taskId)?.status)
        now = run.wakeAtMs
        assertNull(events.due(run.taskId, run.wakeAtMs))
    }

    @Test fun cancellationAndWorkerClickRaceAtExpiryHaveDistinctDurableReasons() = runBlocking(Dispatchers.IO) {
        val cancelled = waitFor("cancel")
        val result = events.human(cancelled.taskId, cancelled.wakeAtMs, false) as DispatchWake.Parked
        assertEquals("USER_CANCELLED", result.run.terminalResult)
        assertNull(events.human(cancelled.taskId, cancelled.wakeAtMs, true))
        val expired = waitFor("expired")
        now = expired.wakeAtMs
        val winner = listOf(
            async { events.human(expired.taskId, expired.wakeAtMs, true) },
            async { events.due(expired.taskId, expired.wakeAtMs) }
        ).awaitAll().filterNotNull().single() as DispatchWake.Parked
        assertEquals("USER_TIMEOUT", winner.run.terminalResult)
        assertEquals("PARKED", db.runById(expired.taskId)?.status)
        assertEquals(1, (disarmed + dismissed).count { it.taskId == expired.taskId })
        assertNull(events.due(expired.taskId, expired.wakeAtMs))
    }

    @Test fun recoveryRearmsFutureWaitAndConvertsEachOverdueWaitOnlyOnce() = runBlocking(Dispatchers.IO) {
        val future = waitFor("future")
        val reply = waitFor("reply", "WAITING_REPLY", 1_000)
        val human = waitFor("verify", delay = 1_000)
        now += 2_000
        val recovered = TaskEvents(store, effects) { now }
        recovered.recover()
        assertEquals(listOf(future), armed.toList())
        val resumed = checkNotNull(db.runById(reply.taskId))
        assertEquals("RESUMING", resumed.status)
        assertTrue("超时" in resumed.wakeEvent)
        assertEquals("USER_TIMEOUT", db.runById(human.taskId)?.terminalResult)
        assertEquals(listOf(human), dismissed.toList())
        now += 2_000
        recovered.recover()
        assertEquals(resumed, db.runById(reply.taskId))
        assertEquals(listOf(human), dismissed.toList())
        assertTrue(disarmed.isEmpty())
    }
}
