package dev.steward

import androidx.sqlite.db.SimpleSQLiteQuery
import kotlinx.serialization.json.*

/** Bound to the trusted task origin. A tool call can never choose another app or conversation. */
internal class FactMemory(
    private val ledger: Ledger, private val options: Options,
    pkg: String, private val conversation: String
) {
    private val scopes = buildList {
        add("global")
        if (options.accepts(pkg) && PACKAGE.matches(pkg)) {
            add("app:$pkg")
            if (conversation.isNotBlank()) add("chat:$pkg|$conversation")
        }
    }

    private fun safe(value: String): Boolean =
        value.isNotBlank() && value.none { it.isISOControl() && it !in "\t\n\r" } &&
            Guard.scrub(value, options) == value && !Guard.sensitive(value) &&
            !CREDENTIAL.containsMatchIn(value) && !IMAGE.containsMatchIn(value)

    suspend fun remember(args: JsonObject): Observation {
        fun rejected(reason: String) = Observation("未保存事实。$reason", "fact-rejected", true)
        if (args.keys.any { it !in FIELDS }) return rejected("包含未知字段。")
        fun field(name: String, max: Int): String? = (args[name] as? JsonPrimitive)
            ?.takeIf { it.isString }?.content?.takeIf { it.length <= max && safe(it) }
        val scope = field("scope", 512)?.takeIf { it in scopes }
            ?: return rejected("只支持 global、当前已授权应用或当前会话。")
        val entity = field("entity", 80)?.trim()
        val key = field("fact_key", 64)?.trim()
        val content = field("content", 600)?.trim()
        if (entity == null || key == null || content == null)
            return rejected("字段无效、过长或包含敏感信息，禁止保存凭据或图片。")
        val days = if ("ttl_days" !in args) 90 else (args["ttl_days"] as? JsonPrimitive)
            ?.takeUnless { it.isString }?.content?.toIntOrNull()?.takeIf { it in 1..365 }
            ?: return rejected("有效期必须为 1 到 365 的整数天数。")
        val now = System.currentTimeMillis()
        ledger.putFact(MemoryFact(scope = scope, entity = entity, factKey = key, content = content,
            updatedAt = now, expiresAt = now + days * 86_400_000L))
        return Observation("已保存事实，有效期为 $days 天。", "remembered")
    }

    suspend fun recall(query: String): JsonArray {
        val terms = linkedMapOf<String, Int>()
        keywords(query.take(2048), terms, 64, 9)
        // All eight conversation hints together score less than one explicit instruction match.
        keywords(conversation.take(512), terms, terms.size + 8, 1)
        if (terms.isEmpty()) return JsonArray(emptyList())
        // Each distinct token is an indexed MATCH. Both FTS4 and FTS5 support this shape.
        // CROSS JOIN keeps the tiny token list outermost and lookups on the fact primary key.
        val values = terms.values.joinToString(",") { "(?,$it)" }
        val allowed = scopes.joinToString(",") { "?" }
        val sql = """WITH tokens(term,weight) AS (VALUES $values)
            SELECT f.* FROM tokens CROSS JOIN memory_facts_fts
            CROSS JOIN memory_facts AS f ON f.id=memory_facts_fts.rowid
            WHERE memory_facts_fts MATCH tokens.term AND f.scope IN ($allowed) AND f.expiresAt>?
            GROUP BY f.id ORDER BY SUM(tokens.weight) DESC, f.updatedAt DESC, f.id DESC LIMIT 5"""
        val params = terms.keys.toList() + scopes + System.currentTimeMillis()
        val rows = ledger.searchFacts(SimpleSQLiteQuery(sql, params.toTypedArray()))
            // A configured secret may have changed since the fact was stored.
            .filter { safe(it.scope) && safe(it.entity) && safe(it.factKey) && safe(it.content) }
        return pack(rows)
    }

    private fun keywords(text: String, terms: MutableMap<String, Int>, limit: Int, weight: Int) {
        val primary = linkedSetOf<String>()
        val stride = linkedSetOf<String>()
        val overlap = linkedSetOf<String>()
        for (match in WORD.findAll(text.lowercase())) {
            val word = match.value
            val isHan = word[0] in '\u3400'..'\u9fff'
            when {
                isHan && word.length in 2..6 -> {
                    for (i in 0 until word.lastIndex) primary += word.substring(i, i + 2)
                }
                isHan && word.length > 6 -> {
                    var i = 0
                    while (i < word.lastIndex) {
                        stride += word.substring(i, i + 2)
                        i += 2
                    }
                    stride += word.substring(word.lastIndex - 1, word.length)
                    var j = 1
                    while (j < word.lastIndex) {
                        overlap += word.substring(j, j + 2)
                        j += 2
                    }
                }
                isHan -> overlap += "$word*"
                word.length <= 64 -> primary += "\"$word\""
            }
        }
        fun addSampled(source: Collection<String>) {
            val fresh = source.filter { it !in terms }
            val room = limit - terms.size
            if (room <= 0 || fresh.isEmpty()) return
            if (fresh.size <= room) {
                fresh.forEach { terms[it] = weight }
            } else {
                for (slot in 0 until room) {
                    val idx = ((slot.toLong() * fresh.size) / room).toInt()
                    terms[fresh[idx]] = weight
                }
            }
        }
        addSampled(primary)
        addSampled(stride)
        addSampled(overlap)
    }

    private fun MemoryFact.payload(text: String) = buildJsonObject {
        put("scope", scope)
        put("entity", entity)
        put("fact_key", factKey)
        put("content", text)
    }

    private fun pack(rows: List<MemoryFact>): JsonArray {
        val full = JsonArray(rows.map { it.payload(it.content) })
        if (full.toString().length <= MAX_CONTEXT) return full
        // Preserve identifiers in full. Reserve space for content, then share the remaining
        // serialized budget fairly. Count escaped quotes, newlines and backslashes as JSON.
        val kept = rows.toMutableList()
        var remaining = MAX_CONTEXT - JsonArray(kept.map { it.payload("") }).toString().length
        while (kept.isNotEmpty() && remaining < kept.size * 16) {
            remaining += kept.removeAt(kept.lastIndex).payload("").toString().length + 1
        }
        return JsonArray(kept.mapIndexed { index, row ->
            val share = remaining / (kept.size - index)
            var text = row.content
            var length = JsonPrimitive(text).toString().length - 2
            if (length > share) {
                var end = 0
                var used = 1 // ellipsis
                while (end < text.length) {
                    val cost = if (text[end] in "\"\\\t\n\r") 2 else 1
                    if (used + cost > share) break
                    used += cost
                    end++
                }
                if (end > 0 && text[end - 1].isHighSurrogate()) end--
                text = text.take(end) + "…"
                length = JsonPrimitive(text).toString().length - 2
            }
            remaining -= length
            row.payload(text)
        })
    }

    private companion object {
        const val MAX_CONTEXT = 1200
        val FIELDS = setOf("scope", "entity", "fact_key", "content", "ttl_days")
        val PACKAGE = Regex("""[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)+""")
        val WORD = Regex("""[\u3400-\u9fff]+|[\p{L}\p{N}&&[^\u3400-\u9fff]]+""")
        val CREDENTIAL = Regex(
            """(?i)密码|密钥|令牌|校验码|安全码|认证码|(?:^|[^a-z0-9])(?:api[ _-]?key|(?:access[ _-]?|refresh[ _-]?)?token|bearer|password|passwd|secret|pin[ _-]?code|otp)(?![a-z0-9])""" +
                """|(?:^|[^a-z0-9])sk-[a-z0-9_-]{8,}|eyJ[a-z0-9_-]{5,}\.[a-z0-9_-]{5,}\.[a-z0-9_-]{4,}|^\s*[0-9]{4,8}\s*$"""
        )
        val IMAGE = Regex("""(?i)data:image/|base64\s*[,=:]|iVBORw0KGgo|/9j/|R0lGOD|UklGR[a-z0-9+/]{5,7}XRUJQ|PHN2Zy|[a-z0-9+/_-]{80,}""")
    }
}
