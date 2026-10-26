package quoi.module.impl.dungeon.recorder

import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import java.util.Locale

/** Draws a recording as a timeline bar: time, the next event, labelled markers and a playhead. */
internal object RouteTimeline {
    const val HEIGHT = 44

    fun seconds(ticks: Int) = String.format(Locale.ROOT, "%.1f", ticks / 20.0)

    /**
     * @param tick the playhead
     * @param selection highlighted tick range, for the editor
     * @return the bar's left x and width, so callers can map mouse positions to ticks
     */
    fun draw(
        ctx: GuiGraphicsExtractor, font: Font, x: Int, y: Int, width: Int,
        total: Int, events: List<TimelineEvent>, tick: Int, selection: IntRange? = null, background: Boolean = true,
    ): IntRange {
        if (background) ctx.fill(x, y, x + width, y + HEIGHT, 0xB0101010.toInt())
        val left = x + 8
        val barWidth = (width - 16).coerceAtLeast(1)
        val ticks = total.coerceAtLeast(1)
        fun at(t: Int) = left + (t.coerceIn(0, ticks) * barWidth / ticks)

        ctx.text(font, "${seconds(tick)} / ${seconds(total)} s", left, y + 4, 0xFFAAAAAA.toInt(), false)
        events.firstOrNull { it.tick > tick && it.label.isNotEmpty() }?.let { next ->
            val text = "Next: ${next.label} in ${seconds(next.tick - tick)} s"
            ctx.text(font, text, x + width - 8 - font.width(text), y + 4, next.colour, false)
        }

        val barY = y + HEIGHT - 12
        selection?.let { s -> ctx.fill(at(s.first), barY - 12, at(s.last + 1).coerceAtLeast(at(s.first) + 1), barY + 4, 0x40FFFFFF) }
        ctx.fill(left, barY - 1, left + barWidth, barY + 2, 0xFF3A3A3A.toInt())
        ctx.fill(left, barY - 1, at(tick), barY + 2, 0xFF6A6A6A.toInt())

        // Labels sit above their markers; one that would overlap the previous label is left out (the marker stays).
        var labelEnd = Int.MIN_VALUE
        events.forEach { e ->
            val mx = at(e.tick)
            ctx.fill(mx - 1, barY - 6, mx + 2, barY + 5, e.colour)
            if (e.label.isEmpty()) return@forEach
            val w = font.width(e.label)
            val lx = (mx - w / 2).coerceIn(left, left + barWidth - w)
            if (lx > labelEnd + 3) {
                ctx.text(font, e.label, lx, barY - 17, e.colour, false)
                labelEnd = lx + w
            }
        }
        val px = at(tick)
        ctx.fill(px - 1, barY - 7, px + 2, barY + 6, 0xFFFFFFFF.toInt())
        return left..(left + barWidth)
    }
}
