package dev.steward.core

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class InterruptCoalescerTest {
    private fun signal(id: Long, text: String, chat: String = "张三", app: String = "im") =
        Signal(id, app, chat, text, timestamp = 0L, key = "same-notification", kind = "NOTIFICATION")

    @Test fun fourFragmentsBecomeOneBatchAfterSlidingQuietWindow() = runTest {
        val batches = mutableListOf<List<Signal>>()
        val coalescer = InterruptCoalescer(this, { testScheduler.currentTime }) { batches.add(it) }
        val messages = listOf("在吗", "明早的会", "改到10点了", "顺便发下文件")
        messages.forEachIndexed { index, text ->
            if (index > 0) advanceTimeBy(1_000)
            coalescer.offer(signal(index.toLong(), text))
        }
        advanceTimeBy(3_499)
        runCurrent()
        assertTrue(batches.isEmpty())
        advanceUntilIdle()
        assertEquals(6_500L, testScheduler.currentTime)
        assertEquals(messages, batches.single().map { it.text })
    }

    @Test fun earlyFlushUsesLastMessageAndUnicodeLength() = runTest {
        val times = mutableMapOf<String, Long>()
        val coalescer = InterruptCoalescer(this, { testScheduler.currentTime }) {
            times[it.first().conversation] = testScheduler.currentTime
        }
        coalescer.offer(signal(1, "可以吗？  ", "question"))
        coalescer.offer(signal(2, "可以。", "period"))
        coalescer.offer(signal(3, "字".repeat(41), "long"))
        coalescer.offer(signal(4, "😄".repeat(40), "short"))
        coalescer.offer(signal(5, "好。", "more"))
        advanceTimeBy(1_000)
        coalescer.offer(signal(6, "还有", "more"))
        advanceUntilIdle()
        assertEquals(
            mapOf("question" to 2_000L, "period" to 2_000L, "long" to 2_000L,
                "short" to 3_500L, "more" to 4_500L),
            times,
        )
    }

    @Test fun busyChatHitsTenSecondHardLimitThenStartsANewWindow() = runTest {
        val flushed = mutableListOf<Pair<Long, Int>>()
        val coalescer = InterruptCoalescer(this, { testScheduler.currentTime }) {
            flushed.add(testScheduler.currentTime to it.size)
        }
        repeat(10) {
            coalescer.offer(signal(it.toLong(), "继续"))
            advanceTimeBy(1_000)
        }
        // The timer is due at exactly 10 s but the dispatcher has not yet run it.
        coalescer.offer(signal(10, "新消息"))
        advanceUntilIdle()
        assertEquals(listOf(10_000L to 10, 13_500L to 1), flushed)
    }

    @Test fun bucketsSeparatePackagesAndChatsAndIgnoreReofferedRow() = runTest {
        val batches = mutableListOf<List<Signal>>()
        val coalescer = InterruptCoalescer(this, { testScheduler.currentTime }) { batches.add(it) }
        val first = signal(1, "你好")
        coalescer.offer(first)
        coalescer.offer(signal(2, "你好", app = "mail"))
        coalescer.offer(signal(3, "你好", chat = "客户B"))
        advanceTimeBy(1_000)
        coalescer.offer(first)
        advanceUntilIdle()
        assertEquals(3_500L, testScheduler.currentTime)
        assertEquals(setOf(1L, 2L, 3L), batches.map { it.single().id }.toSet())
    }

    @Test fun identicalTitlesFromTwoNotificationKeysNeverShareContent() = runTest {
        val batches = mutableListOf<List<Signal>>()
        val coalescer = InterruptCoalescer(this, { testScheduler.currentTime }) { batches.add(it) }
        coalescer.offer(signal(1, "甲").copy(key = "room-1"))
        coalescer.offer(signal(2, "乙").copy(key = "room-2"))
        advanceUntilIdle()
        assertEquals(setOf("甲", "乙"), batches.map { it.single().text }.toSet())
    }

    @Test fun manualDrainCancelsTimersWithoutDuplicateEmission() = runTest {
        val emitted = mutableListOf<Long>()
        val coalescer = InterruptCoalescer(this, { testScheduler.currentTime }) { batch ->
            emitted.addAll(batch.map { it.id })
        }
        coalescer.offer(signal(1, "马上停机"))
        coalescer.flushAll()
        coalescer.flushAll()
        assertEquals(listOf(1L), emitted)
        coalescer.offer(signal(2, "重新开始"))
        advanceUntilIdle()
        assertEquals(listOf(1L, 2L), emitted)
    }
}
