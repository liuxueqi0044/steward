package dev.steward.ui

import org.junit.Assert.*
import org.junit.Test

class UiCardTest {
    private fun row(slot: Int, parent: Int?, label: String, y: Int, x: Int = 40) =
        UiItem(slot, parent, 0, label, "", "", x, y)

    private val card = row(1, null, "", 200, 240).copy(button = true, children = 2, anchor = "view/card")

    @Test fun interleavedCardsUseReadingOrderAndKeepOriginalTargets() {
        val other = card.copy(slot = 2, y = 440, label = "推荐")
        val wrapper = row(3, 1, "", 180).copy(children = 2)
        val flat = UiSemantics.flatten(listOf(
            card, other, wrapper, row(4, 1, "已结束", 260),
            row(5, 2, "另一场", 400), row(6, 2, "推荐", 450),
            row(7, 3, "周五", 180, 300), row(8, 3, "读书会", 180).copy(anchor = "view/title")
        ))
        assertEquals(listOf("读书会 · 周五 · 已结束", "推荐 · 另一场"), flat.map { it.label })
        assertEquals(card, flat.first().copy(label = "", card = null))
        assertEquals("[#9] btn \"读书会 · 周五 · 已结束\" (240,200)", flat.first().render(9))
        val ids = mapOf(9 to flat.first(), 10 to flat.last())
        val rows = UiSemantics.semanticRows(flat)
        assertEquals("推荐", rows.last().label)
        for (name in listOf("读书会", flat.first().label)) {
            assertTrue(UiSemantics.uniqueButton(rows, ids, name))
            assertEquals(9, UiSemantics.resolve(rows, ids, name, 9))
        }
        assertTrue(UiSemantics.uniqueButton(rows, ids, "推荐"))
        assertFalse(UiSemantics.uniqueButton(rows, ids, "已结束"))
        assertThrows(UiBlocked::class.java) { UiSemantics.resolve(rows, ids, "读书会", 10) }
    }

    @Test fun controlsListBoundariesAndOrphansNeverDonateTheirChildren() {
        val nested = row(3, 1, "", 215).copy(button = true, children = 2, enabled = false)
        val edit = row(4, 1, "草稿", 245).copy(edit = true, button = true, children = 1)
        val scroll = row(5, 1, "", 300).copy(scroll = true, children = 1)
        val rest = listOf(row(8, 4, "输入提示", 245), row(9, 5, "滚动区", 310),
            row(10, 1, "列表内容", 330).copy(inList = true), row(11, 999, "其他", 360))
        val flat = UiSemantics.flatten(listOf(
            card.copy(children = 5), row(2, 1, "展览", 150), nested, edit, scroll,
            row(6, 3, "预约", 210), row(7, 3, "免费", 225)
        ) + rest)
        assertEquals(listOf(1, 3, 4, 5, 8, 9, 10, 11), flat.map { it.slot })
        assertEquals("展览", flat.first().label)
        assertEquals("预约 · 免费", flat[1].label)
        assertEquals(nested, flat[1].copy(label = "", card = null))
        assertEquals(listOf(edit, scroll) + rest, flat.drop(2))
        assertFalse(UiSemantics.uniqueButton(flat, mapOf(2 to flat[1]), "预约"))
    }

    @Test fun readingOrderUsesTextPositionsAndAFullWrapperCannotOverrunTheLimit() {
        val wrapper = row(2, 1, "", 299).copy(children = 1)
        val heading = row(4, 2, "靠上", 120)
        val flat = UiSemantics.flatten(listOf(card, wrapper, row(3, 1, "靠下", 220), heading))
        assertEquals("靠上 · 靠下", flat.single().label)
        val full = UiSemantics.flatten(listOf(card.copy(children = 1),
            wrapper.copy(label = "甲".repeat(160), children = 2), heading, row(5, 2, "附注", 240)))
        assertEquals(listOf("甲".repeat(160), "靠上", "附注"), full.map { it.label })
    }

    @Test fun onlyFullyCoveredTextDisappearsAndRenderingUsesTheWholeCardBudget() {
        val title = "甲".repeat(115)
        val rest = row(4, 1, "乙".repeat(60), 230)
        val flat = UiSemantics.flatten(listOf(card.copy(children = 3), row(2, 1, title, 130),
            row(3, 1, "可见结尾", 145), rest))
        assertEquals(2, flat.size)
        assertEquals(rest, flat.last())
        assertTrue(flat.first().render(1).contains("可见结尾"))
        val longText = row(2, 1, "甲".repeat(158) + "📚".repeat(10) + "保留原文", 145)
        val long = UiSemantics.flatten(listOf(card.copy(children = 1), longText))
        assertEquals(longText, long.last())
        assertTrue(long.first().label.length in 150..160)
        assertTrue(long.first().label.endsWith("…"))
        assertFalse(long.first().label.dropLast(1).last().isHighSurrogate())
        assertThrows(UiBlocked::class.java) {
            UiSemantics.resolve(long, mapOf(1 to long.first()), long.first().label, 1)
        }
    }

    @Test fun matchingNeverIgnoresAnOmittedDuplicateCardOrIncludesAnUnrelatedLabel() {
        val flat = UiSemantics.flatten(listOf(card, card.copy(slot = 2, y = 390),
            row(3, 1, "同名", 130), row(4, 1, "上午", 155),
            row(5, 2, "同名", 370), row(6, 2, "下午", 410)))
        val ids = mapOf(1 to flat.first())
        assertFalse(UiSemantics.uniqueButton(UiSemantics.semanticRows(flat), ids, "同名"))
        assertThrows(UiBlocked::class.java) { UiSemantics.resolve(flat, ids, "同名", 1) }
        assertEquals(1, UiSemantics.resolve(flat, ids, flat.first().label, 1))
        val named = card.copy(label = "保留原有完整且有明确含义的按钮文字")
        val rows = listOf(named, row(2, 1, "摘要", 130), row(3, 1, "详情", 150))
        assertEquals(rows, UiSemantics.flatten(rows))
    }

    @Test fun originalChallengePaymentAndConversationFieldsStillGovernActions() {
        val edit = row(10, null, "", 890).copy(edit = true)
        val send = row(11, null, "发送", 885).copy(button = true, children = 1)
        val chat = listOf(edit, send, row(12, 11, "附注", 890))
        val header = listOf(card.copy(y = 85), row(2, 1, "客人甲", 65).copy(heading = true),
            row(3, 1, "在线", 90))
        val flat = UiSemantics.flatten(header + chat)
        assertEquals(edit, UiSemantics.editor(flat, "客人甲", "", 0, 1000))
        assertEquals(11, UiSemantics.sendButton(flat, edit, 1000).slot)
        for (page in listOf(
            listOf(card.copy(label = "确认付款"), row(2, 1, "商户", 170)),
            listOf(card, row(2, 1, "款项", 170), row(3, 1, "确认支付", 180)),
            listOf(card, row(2, 1, "页面标题", 170), row(3, 1, "支付密码", 180).copy(heading = true)),
            listOf(card, row(2, 1, "收款方：示例", 170), row(3, 1, "备注", 180),
                row(4, null, "支付", 230).copy(button = true, inList = true))
        )) {
            assertThrows(UiBlocked::class.java) {
                UiSemantics.checkPage(UiSemantics.flatten(page + chat), "ChatActivity", "", 0, 1000, false)
            }
        }
        val body = UiSemantics.flatten(listOf(card, row(2, 1, "消息", 170),
            row(3, 1, "验证码 123456", 180)).map { it.copy(inList = true) } + chat)
        UiSemantics.checkPage(body, "ChatActivity", "", 0, 1000, false)
        assertFalse(body.first().render(1).contains("123456"))
    }
}
