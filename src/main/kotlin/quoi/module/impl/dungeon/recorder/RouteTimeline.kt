package quoi.module.impl.dungeon.recorder

import net.minecraft.client.gui.GuiGraphicsExtractor
import quoi.QuoiMod.mc
import quoi.utils.ui.rendering.NVGRenderer
import quoi.utils.ui.rendering.NVGSpecialRenderer
import java.util.Locale

/** Draws a recording as a timeline bar: time, the next event, labelled markers and a playhead. */
internal object RouteTimeline {
    const val HEIGHT = 44

    private const val PANEL = 0xE0161616.toInt()
    private const val TRACK = 0xFF2C2C2C.toInt()
    private const val PLAYED = 0xFF4A4A4A.toInt()
    private const val MUTED = 0xFF8C8C8C.toInt()
    private const val TEXT = 8.5f

    fun seconds(ticks: Int) = String.format(Locale.ROOT, "%.1f", ticks / 20.0)

    /**
     * @param tick the playhead
     * @param selection highlighted tick range, for the editor
     * @return the bar's left and right x, so callers can map mouse positions to ticks
     */
    fun draw(
        ctx: GuiGraphicsExtractor, x: Int, y: Int, width: Int,
        total: Int, events: List<RouteAction>, tick: Int, selection: IntRange? = null, background: Boolean = true,
        selected: RouteAction? = null,
    ): IntRange {
        val left = x + 10f
        val barWidth = (width - 20f).coerceAtLeast(1f)
        val ticks = total.coerceAtLeast(1)
        fun at(t: Int) = left + t.coerceIn(0, ticks) * barWidth / ticks
        val barY = y + HEIGHT - 11f
        val next = events.firstOrNull { it.tick > tick && it.label.isNotEmpty() }
        val font = NVGRenderer.defaultFont
        val scale = mc.window.guiScale.toFloat()

        // NanoVG draws in window pixels; everything below is in GUI pixels, scaled once.
        NVGSpecialRenderer.draw(ctx, 0, 0, ctx.guiWidth(), ctx.guiHeight()) {
            NVGRenderer.push()
            NVGRenderer.scale(scale, scale)
            if (background) NVGRenderer.rect(x.toFloat(), y.toFloat(), width.toFloat(), HEIGHT.toFloat(), PANEL, 6f)

            NVGRenderer.text("${seconds(tick)} / ${seconds(total)} s", left, y + 6f, TEXT, MUTED, font)
            next?.let {
                val text = "Next: ${it.label} in ${seconds(it.tick - tick)} s"
                NVGRenderer.text(text, x + width - 10f - NVGRenderer.textWidth(text, TEXT, font), y + 6f, TEXT, it.colour, font)
            }

            selection?.let { s ->
                val sx = at(s.first)
                NVGRenderer.rect(sx, barY - 16f, (at(s.last + 1) - sx).coerceAtLeast(2f), 22f, 0x30FFFFFF, 3f)
            }
            NVGRenderer.rect(left, barY - 2f, barWidth, 4f, TRACK, 2f)
            NVGRenderer.rect(left, barY - 2f, at(tick) - left, 4f, PLAYED, 2f)

            // Labels sit above their markers; one that would overlap the previous label is left out (the marker stays).
            var labelEnd = Float.NEGATIVE_INFINITY
            events.forEach { e ->
                val mx = at(e.tick)
                if (e.label.isEmpty()) NVGRenderer.rect(mx - 1f, barY - 4f, 2f, 8f, e.marker, 1f)
                else NVGRenderer.rect(mx - 1.5f, barY - 6f, 3f, 12f, e.marker, 1.5f)
                if (e.label.isEmpty()) return@forEach
                val w = NVGRenderer.textWidth(e.label, TEXT, font)
                val lx = (mx - w / 2).coerceIn(left - 2f, left + barWidth - w + 2f)
                if (lx > labelEnd + 4f) {
                    NVGRenderer.text(e.label, lx, barY - 18f, TEXT, e.colour, font)
                    labelEnd = lx + w
                }
            }

            selected?.let { a ->
                val mx = at(a.tick)
                NVGRenderer.hollowRect(mx - 3.5f, barY - 8.5f, 7f, 17f, 1.5f, 0xFFFFFFFF.toInt(), 3f)
            }
            val px = at(tick)
            NVGRenderer.rect(px - 1f, barY - 7f, 2f, 14f, 0xFFFFFFFF.toInt(), 1f)
            NVGRenderer.circle(px, barY, 3f, 0xFFFFFFFF.toInt())
            NVGRenderer.pop()
        }
        return left.toInt()..(left + barWidth).toInt()
    }
}
