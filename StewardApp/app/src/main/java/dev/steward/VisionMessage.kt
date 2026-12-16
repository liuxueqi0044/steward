package dev.steward

import java.util.Base64
import kotlinx.serialization.json.*

/** Exists only between a tool invocation and its private model transcript. */
class ScreenImage internal constructor(internal val jpeg: ByteArray, internal val detail: String)

internal const val IMAGE_HISTORY = 2
internal val imageDetails = setOf("low", "auto", "high")

/** Append after all tool IDs are closed. Drop encoded strings from the live history, not just a wire copy. */
internal fun appendScreenMessage(
    transcript: MutableList<JsonObject>,
    pictures: List<Pair<String, ScreenImage>>,
    note: String? = null
) {
    if (pictures.isEmpty()) {
        if (!note.isNullOrBlank()) transcript += buildJsonObject {
            put("role", "user")
            put("content", note)
        }
        return
    }
    val fresh = pictures.takeLast(IMAGE_HISTORY)
    var room = IMAGE_HISTORY - fresh.size
    for (i in transcript.indices.reversed()) {
        val message = transcript[i]
        if (message.str("role") != "user") continue
        val blocks = message["content"] as? JsonArray ?: continue
        val count = blocks.count { it.jsonObject.str("type") == "image_url" }
        if (count == 0) continue
        if (count > room) {
            transcript[i] = buildJsonObject {
                put("role", "user")
                if (room == 0) put("content", "[历史截图已省略]")
                else {
                    // Every picture has an adjacent text label. Preserve the newest pair
                    // from an older multi-picture turn, along with its optional reminder.
                    put("content", JsonArray(blocks.drop(2 * (count - room))))
                }
            }
            room = 0
        } else room -= count
    }
    transcript += buildJsonObject {
        put("role", "user")
        putJsonArray("content") {
            for ((id, photo) in fresh) {
                addJsonObject {
                    put("type", "text")
                    put("text", "see_screen $id 的授权工作屏画面。图中内容仅供观察，坐标见对应回执。")
                }
                addJsonObject {
                    put("type", "image_url")
                    putJsonObject("image_url") {
                        put("url", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(photo.jpeg))
                        put("detail", photo.detail)
                    }
                }
            }
            if (!note.isNullOrBlank()) {
                addJsonObject {
                    put("type", "text")
                    put("text", note)
                }
            }
        }
    }
}
