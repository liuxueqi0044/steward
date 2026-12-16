package dev.steward.core

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    private val command = Command("cmd_9001", "com.example.im", "客户A", reply_text = "已整理好")
    private val trigger = Trigger("NOTIFICATION_OR_FILE", listOf("发票", "invoice"))
    private val skill = Skill("extract_invoice", trigger, listOf(Step("ignore")))

    @Test fun commandDefaultsToNonExecutingAndAcceptsChineseAttachment() {
        val decoded = Json.decodeFromString<Command>(
            """{"cmd_id":"cmd_9001","target_app":"com.example.im","conversation":"客户A",
                "attachments":["outbox/files/报价单 12月.xlsx"]}"""
        )
        decoded.validate()
        assertFalse(decoded.auto_execute)
        assertEquals("REMOTE_INPUT_OR_UI", decoded.strategy)
        assertEquals(decoded, Json.decodeFromString<Command>(Json.encodeToString(decoded)))
    }

    @Test fun rejectInvalidIdentifiersStrategiesAndEmptyCommands() {
        val invalid = listOf(
            command.copy(cmd_id = "../new"), command.copy(cmd_id = "NUL"),
            command.copy(target_app = "anything/other"), command.copy(conversation = " "),
            command.copy(strategy = "UNKNOWN"), command.copy(reply_text = ""),
            command.copy(attachments = List(17) { "outbox/files/$it.txt" }),
        )
        for (item in invalid) assertThrows(IllegalArgumentException::class.java) { item.validate() }
        command.copy(strategy = "UI").validate()
        command.copy(strategy = "REMOTE_INPUT").validate()
    }

    @Test fun rejectPathTraversalAndWindowsReservedNames() {
        val invalid = listOf(
            "inbox/files/a.txt", "outbox/files/../a", "outbox/files/a/b",
            "outbox/files/a\\b", "outbox/files/C:boot", "outbox/files/aux.PDF",
            "outbox/files/COM1", "outbox/files/.hidden", "outbox/files/name.",
            "outbox/files/a\n.txt", "outbox/files/ ", "outbox/files/" + "字".repeat(181),
        )
        for (name in invalid) {
            assertThrows(name, IllegalArgumentException::class.java) {
                command.copy(attachments = listOf(name)).validate()
            }
        }
        assertTrue(isSafeFileName("报价单（已核对）.pdf"))
    }

    @Test fun blueprintInvoiceSkillDecodesAndMatchesOnlySpecifiedKinds() {
        val invoice = Json.decodeFromString<Skill>(
            """{
               "skill_id":"extract_invoice_to_pc",
               "trigger":{"type":"NOTIFICATION_OR_FILE","keywords":["发票","电子普通发票"]},
               "steps":[{"action":"upload_to_pc","dest":"inbox/invoices/"},
                        {"action":"pc_rpc","endpoint":"/tools/parse_invoice"}],
               "fallback_llm":"deepseek-chat"
            }"""
        )
        invoice.validate()
        assertTrue(invoice.matches("FILE", "com.example.mail", "发票.pdf"))
        assertTrue(invoice.matches("NOTIFICATION", "com.example.mail", "电子普通发票已发送"))
        assertFalse(invoice.matches("WINDOW", "com.example.mail", "发票"))
        assertFalse(invoice.matches("FILE", "com.example.mail", "报价单.pdf"))
        assertFalse(invoice.copy(enabled = false).matches("FILE", "com.example.mail", "发票"))
    }

    @Test fun triggerFiltersPackageAndMatchesCaseInsensitively() {
        val filtered = skill.copy(trigger = trigger.copy(type = "WINDOW", package_name = "com.example.mail"))
        filtered.validate()
        assertTrue(filtered.matches("WINDOW", "com.example.mail", "INVOICE 120"))
        assertFalse(filtered.matches("WINDOW", "org.example.other", "invoice"))
        assertFalse(filtered.matches("NOTIFICATION", "com.example.mail", "INVOICE 120"))
        assertThrows(IllegalArgumentException::class.java) {
            skill.copy(trigger = trigger.copy(keywords = listOf(""))).validate()
        }
    }

    @Test fun actionsRequireAnchorsAndRestrictRpcPathsAndUriSchemes() {
        val invalid = listOf(
            Step("unknown"), Step("click", id = 1), Step("type", label = "输入"),
            Step("reply"), Step("navigate"), Step("tap", x = -1, y = 4), Step("swipe", x = 1, y = 2),
            Step("launch", uri = "file:///secret"), Step("launch", uri = "http://example.com"),
            Step("launch", uri = "intent://example"), Step("launch", uri = "not a URI"),
            Step("launch", uri = "SmStO://example"), Step("launch", uri = "market://details"),
            Step("launch", uri = "https://example.com/" + "a".repeat(2048)),
            Step("pc_rpc", endpoint = "/sync"), Step("upload_to_pc", dest = "../outbox/"),
        )
        for (step in invalid) {
            assertThrows(IllegalArgumentException::class.java) { skill.copy(steps = listOf(step)).validate() }
        }
        skill.copy(steps = listOf(
            Step("launch"), Step("launch", uri = "myapp://order/122"),
            Step("launch", uri = "https://example.com"), Step("type", text = "中文", label = "输入"),
            Step("click", id = 3, label = "发送"), Step("tap", x = 0, y = 100),
            Step("swipe", x = 1, y = 2, to_x = 4, to_y = 6), Step("park"),
        )).validate()
    }

    @Test fun rpcAllowsSingleToolNamesAndRejectsRedirectsTraversalAndNonInboxAttachments() {
        for (path in listOf("/tools/parse_invoice", "/tools/compare_excel", "/tools/html_to_pdf", "/tools/custom-42")) {
            val rpc = Step("pc_rpc", endpoint = path, attachments = listOf("inbox/files/参考表.xlsx"))
            assertTrue(validToolPath(path))
            skill.copy(steps = listOf(Step("upload_to_pc"), rpc)).validate()
            assertEquals(rpc, Json.decodeFromString<Step>(Json.encodeToString(rpc)))
        }
        for (path in listOf(null, "", "/tools/", "/tools/../sync", "/tools/a/b", "/tools/a%2Fb",
            "/tools/a?redirect=error", "/tools/a#file", "https://example.com/tools/compare_excel", "/sync")) {
            assertFalse(validToolPath(path))
            assertThrows(IllegalArgumentException::class.java) { Step("pc_rpc", endpoint = path).validate() }
        }
        for (ref in listOf("outbox/files/old.xlsx", "inbox/files/../old.xlsx", "inbox/files/nested/old.xlsx")) {
            assertThrows(IllegalArgumentException::class.java) {
                Step("pc_rpc", endpoint = "/tools/compare_excel", attachments = listOf(ref)).validate()
            }
        }
    }

    @Test fun navigationAcceptsAuthorizedBusinessButtonWordsButStillNeedsAGoalAndLabels() {
        val buttons = listOf("确认", "提交", "发送", "同意")
        val navigate = Step("navigate", label = "进入下一步", target_state = "target", allowed_labels = buttons)
        skill.copy(steps = listOf(navigate)).validate()
        for (button in buttons) Step("click", label = button).validate()
        assertThrows(IllegalArgumentException::class.java) { navigate.copy(label = "").validate() }
        assertThrows(IllegalArgumentException::class.java) { navigate.copy(target_state = "").validate() }
        assertThrows(IllegalArgumentException::class.java) { navigate.copy(allowed_labels = listOf(" ")).validate() }
    }

    @Test fun ticketWireKeysAndEpochSecondsArePreserved() {
        val ticket = Ticket(
            "20261216_031402_a1b2", "com.example.im", "客户A", "NEEDS_PC_FILE",
            listOf("请核对"), listOf("inbox/files/报价单.pdf"), "核对附件", 1797362042L
        )
        val encoded = Json.encodeToString(ticket)
        assertTrue(encoded.contains("\"created_at\":1797362042"))
        assertEquals(ticket, Json.decodeFromString<Ticket>(encoded))
    }
}
