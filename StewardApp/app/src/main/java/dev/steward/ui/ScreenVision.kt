package dev.steward.ui

import android.graphics.*
import dev.steward.Options
import dev.steward.WORK_HEIGHT
import dev.steward.WORK_WIDTH
import java.io.ByteArrayOutputStream

internal data class Mark(val id: Int, val bounds: Rect)

internal class MarkedFrame(val page: UiPage, val count: Int, val jpeg: ByteArray, val width: Int, val height: Int) {
    fun receipt() = "工作屏 #${page.displayId}，JPEG $width×$height。标注 $count 个可操作控件，#编号对应本次读树。" +
        "tap/swipe 用原屏 $WORK_WIDTH×$WORK_HEIGHT 逻辑坐标，左上角 (0,0)，不要使用缩图像素。"
}

/** Called under the per-display mutex. Never request MediaProjection or read display zero. */
internal fun StewardAccessibility.markedFrame(
    pkg: String, display: Int, options: Options, acquire: (Long) -> Bitmap?
): MarkedFrame {
    if (display <= 0) throw UiUnavailable("主屏没有工作屏画面")
    var frame = capture(pkg, display, vision = options)
    val since = windowSinceMs(display)
    val bitmap = acquire(since) ?: throw UiUnavailable("当前窗口暂无可用画面")
    try {
        val visible = Region(frame.target.visible)
        current(frame.page)
        // A password editor can appear without a new window. Recheck content once if it
        // changed during the pixel copy. Ordinary refreshes do not invalidate the task.
        if (changes(display).value != frame.generation) frame = capture(pkg, display, vision = options)
        if (!visible.op(frame.target.visible, Region.Op.INTERSECT)) throw UiUnavailable("目标窗口被遮挡")
        val marks = frame.ids.mapNotNull { (id, item) ->
            if (!item.interactive || !item.enabled || !visible.contains(item.x, item.y)) return@mapNotNull null
            val node = frame.nodes[item.slot] ?: return@mapNotNull null
            node.checkInput()
            val rect = Rect().also(node::getBoundsInScreen)
            if (!rect.intersect(frame.target.bounds)) null else Mark(id, rect)
        }
        ScreenMarks.draw(bitmap, visible, marks)
        val bytes = ScreenMarks.jpeg(bitmap)
        current(frame.page)
        if (sameWindow(frame).visible != visible) throw UiUnavailable("画面可见区域已变化")
        return MarkedFrame(frame.page, marks.size, bytes, bitmap.width, bitmap.height)
    } finally {
        bitmap.recycle()
    }
}

/** WorkScreen exposes a fixed portrait surface. Use absolute screen coordinates even in a sub-window. */
internal object ScreenMarks {
    const val MAX_BYTES = 350 * 1024

    fun project(rect: Rect, width: Int, height: Int): RectF {
        val sx = width / WORK_WIDTH.toFloat()
        val sy = height / WORK_HEIGHT.toFloat()
        return RectF(rect.left * sx, rect.top * sy, rect.right * sx, rect.bottom * sy)
    }

    fun draw(bitmap: Bitmap, visible: Region, marks: List<Mark>) {
        val w = bitmap.width
        val h = bitmap.height
        val canvas = Canvas(bitmap)
        // Mask input methods, floating windows and any area outside the authorized app.
        val mask = visible.boundaryPath
        mask.fillType = Path.FillType.INVERSE_EVEN_ODD
        canvas.save()
        canvas.scale(w / WORK_WIDTH.toFloat(), h / WORK_HEIGHT.toFloat())
        canvas.drawPath(mask, Paint().apply { color = Color.rgb(32, 35, 42) })
        canvas.restore()

        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; isFakeBoldText = true }
        val box = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(10, 51, 102) }
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0, 183, 244)
            strokeWidth = 1.6f
            style = Paint.Style.STROKE
        }
        val badges = mutableListOf<RectF>()
        fun badge(text: String, bounds: RectF, tick: Boolean = false) {
            ink.textSize = if (tick) 11f else 15f
            val bw = ink.measureText(text) + 8f
            val bh = ink.textSize + 5f
            fun at(x: Float, y: Float): RectF {
                val left = x.coerceIn(0f, w - bw)
                val top = y.coerceIn(0f, h - bh)
                return RectF(left, top, left + bw, top + bh)
            }
            val first = at(bounds.left, bounds.top)
            val area = if (tick) first else listOf(first, at(bounds.right - bw, bounds.top),
                at(bounds.left, bounds.bottom - bh), at(bounds.right - bw, bounds.bottom - bh),
                at(bounds.left, bounds.top - bh)).firstOrNull { r -> badges.none { RectF.intersects(it, r) } } ?: first
            badges += area
            box.alpha = if (tick) 185 else 240
            canvas.drawRoundRect(area, 3f, 3f, box)
            canvas.drawText(text, area.left + 4f, area.bottom - 4f, ink)
        }
        for (x in 0..WORK_WIDTH step WORK_WIDTH / 4) {
            val p = x * w / WORK_WIDTH.toFloat()
            canvas.drawLine(p, 0f, p, 22f, line)
            badge(x.toString(), RectF(p, 0f, p, 0f), true)
        }
        for (y in WORK_HEIGHT / 8..WORK_HEIGHT step WORK_HEIGHT / 8) {
            val p = y * h / WORK_HEIGHT.toFloat()
            canvas.drawLine(0f, p, 38f, p, line)
            badge(y.toString(), RectF(0f, p, 0f, p), true)
        }
        val rects = marks.map { it.id to project(it.bounds, w, h) }
        rects.forEach { (_, rect) -> canvas.drawRect(rect, line) }
        rects.forEach { (id, rect) -> badge("#$id", rect) }
    }

    fun jpeg(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream(160 * 1024)
        for (quality in intArrayOf(86, 72, 55, 38, 22, 12)) {
            out.reset()
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() in 1..MAX_BYTES)
                return out.toByteArray()
        }
        throw UiUnavailable("当前画面压缩后仍过大")
    }
}
