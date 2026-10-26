package quoi.module.impl.dungeon.recorder

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.lwjgl.glfw.GLFW
import quoi.api.colour.Colour
import quoi.utils.ChatUtils.modMessage
import quoi.utils.render.drawLine
import quoi.utils.render.drawWireFrameBox
import quoi.utils.ui.data.Radii
import quoi.utils.ui.rendering.NVGRenderer
import quoi.utils.ui.rendering.NVGSpecialRenderer
import java.util.Locale

/**
 * Timeline editor for one saved recording. The world stays visible: the route is drawn as a path with a box where you
 * were at the cursor. Scrub with the mouse or arrow keys, mark A and B, then trim to them, cut between them or remove
 * standing-still time. Nothing is written until Save.
 */
internal class RecordingEditorScreen(
    private val recorder: MovementRecorder,
    private val routeName: String,
    private val original: BossRecording,
) : Screen(Component.literal("Recording editor")) {
    private var route = original
    private val history = ArrayDeque<BossRecording>()
    private var events = RecordingEdits.events(route)
    private var cursor = 0
    private var markA: Int? = null
    private var markB: Int? = null
    private var dragging = false
    private var bar = 0..1
    private var status = "Drag to scrub, arrows step (Shift: 1 s), right-click sets A then B."
    private var statusColour = 0xFFAAAAAA.toInt()
    private var world: BossRecording? = null
    private var worldOf: BossRecording? = null
    private var saved = false

    private val selection: IntRange?
        get() {
            val a = markA ?: return null
            val b = markB ?: return null
            return minOf(a, b)..maxOf(a, b)
        }

    private fun edit(message: String, change: (BossRecording) -> BossRecording) {
        val next = change(route)
        if (next == route) return say("Nothing to change.", false)
        if (next.frames.size < 2) return say("That would leave an empty recording.", false)
        history.addLast(route)
        if (history.size > 50) history.removeFirst()
        set(next)
        markA = null; markB = null
        say(message, true)
    }

    private fun set(next: BossRecording) {
        route = next
        events = RecordingEdits.events(route)
        cursor = cursor.coerceIn(0, route.frames.lastIndex)
    }

    private fun say(text: String, good: Boolean) {
        status = text
        statusColour = if (good) 0xFF77DD77.toInt() else 0xFFFF7766.toInt()
    }

    private fun trimToSelection() {
        val s = selection ?: return say("Set A and B first: playback keeps only A to B.", false)
        edit("Trimmed to ${RouteTimeline.seconds(s.first)}-${RouteTimeline.seconds(s.last)} s.") { RecordingEdits.trim(it, s.first, s.last) }
    }

    private fun cutSelection() {
        val s = selection ?: return say("Set A and B first: the ticks between them are removed.", false)
        if (s.first == 0 || s.last >= route.frames.lastIndex) return say("Use Trim for the start or end of the route.", false)
        val jump = RecordingEdits.cutJump(route, s.first, s.last + 1)
        // Playback would teleport you across the gap; only cut where you ended up back at the same spot.
        if (jump > 0.3) return say(String.format(Locale.ROOT, "A and B are %.2f blocks apart; cut only where you stood at the same spot.", jump), false)
        edit("Cut ${RouteTimeline.seconds(s.last + 1 - s.first)} s.") { RecordingEdits.cut(it, s.first, s.last + 1) }
    }

    private fun removeIdle() {
        val (next, removed) = RecordingEdits.removeIdle(route)
        if (removed == 0) return say("No standing-still stretches of 0.5 s or more.", false)
        edit("Removed ${RouteTimeline.seconds(removed)} s of standing still.") { next }
    }

    private fun undo() {
        val previous = history.removeLastOrNull() ?: return say("Nothing to undo.", false)
        set(previous)
        say("Undone.", true)
    }

    private fun save() {
        if (route == original && history.isEmpty()) return say("No changes to save.", false)
        if (recorder.editorSave(routeName, original, route)) { saved = true; onClose() }
    }

    private class EditorButton(val label: String, val tip: String, val primary: Boolean = false, val action: () -> Unit)

    private val buttons = listOf(
        EditorButton("Set A", "Mark A at the cursor ([ key, or right-click the bar).") { markA = cursor },
        EditorButton("Set B", "Mark B at the cursor (] key, or right-click the bar again).") { markB = cursor },
        EditorButton("Trim", "Keep only A to B; the start ring moves to the new start on save.", action = ::trimToSelection),
        EditorButton("Cut", "Remove A to B. Only where you're back at the same spot, or playback would jump.", action = ::cutSelection),
        EditorButton("Remove idle", "Shorten every stretch of standing still (0.5 s or more) to 0.1 s.", action = ::removeIdle),
        EditorButton("Undo", "Undo the last edit (Ctrl+Z).", action = ::undo),
        EditorButton("Save", "Write the recording; a backup is kept (Ctrl+S).", primary = true, action = ::save),
        EditorButton("Close", "Close; unsaved changes are discarded (Esc).", action = ::onClose),
    )

    private val cardHeight = 18 + RouteTimeline.HEIGHT + 26 + 24
    private val cardTop get() = height - 8 - cardHeight
    private val barTop get() = cardTop + 16

    /** Button rectangles (x, y, w, h) in GUI pixels, laid out in one row at the bottom of the card. */
    private fun buttonRects(): List<FloatArray> {
        val gap = 4f
        val w = (width - 32f - gap * (buttons.size - 1)) / buttons.size
        return buttons.indices.map { i -> floatArrayOf(16f + i * (w + gap), (cardTop + cardHeight - 24).toFloat(), w, 16f) }
    }

    private fun buttonAt(x: Double, y: Double): Int? = buttonRects().indexOfFirst { r -> x >= r[0] && x <= r[0] + r[2] && y >= r[1] && y <= r[1] + r[3] }.takeIf { it >= 0 }

    // No blur or dim: you edit while looking at the route in the world.
    override fun extractBackground(ctx: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, deltaTicks: Float) {}

    override fun extractRenderState(ctx: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, deltaTicks: Float) {
        val top = cardTop.toFloat()
        val unsaved = route != original
        val where = if (route.floor == RoomFrames.ROOM) route.phase else "${route.floor} ${route.phase}"
        val labelA = markA?.let { "A ${RouteTimeline.seconds(it)} s" } ?: "A -"
        val labelB = markB?.let { "B ${RouteTimeline.seconds(it)} s" } ?: "B -"
        val info = "$labelA    $labelB    ${frameInfo(cursor)}"
        val hovered = buttonAt(mouseX.toDouble(), mouseY.toDouble())
        val line = hovered?.let { buttons[it].tip } ?: status
        val lineColour = if (hovered != null) 0xFF8C8C8C.toInt() else statusColour
        val rects = buttonRects()
        val font = NVGRenderer.defaultFont
        val scale = minecraft.window.guiScale.toFloat()
        val w = width.toFloat()

        NVGSpecialRenderer.draw(ctx, 0, 0, width, height) {
            NVGRenderer.push()
            NVGRenderer.scale(scale, scale)
            NVGRenderer.dropShadow(8f, top, w - 16f, cardHeight.toFloat(), 12f, 2f, Radii(8f, 8f, 8f, 8f))
            NVGRenderer.rect(8f, top, w - 16f, cardHeight.toFloat(), 0xFA141414.toInt(), 8f)
            NVGRenderer.text(routeName, 18f, top + 8f, 10f, 0xFFFFFFFF.toInt(), font)
            NVGRenderer.text(where, 18f + NVGRenderer.textWidth(routeName, 10f, font) + 8f, top + 9f, 8.5f, 0xFF8C8C8C.toInt(), font)
            if (unsaved) {
                val text = "unsaved"
                NVGRenderer.text(text, w - 18f - NVGRenderer.textWidth(text, 8.5f, font), top + 9f, 8.5f, 0xFFF5923E.toInt(), font)
            }
            val infoY = top + 16f + RouteTimeline.HEIGHT + 2f
            NVGRenderer.text(info, 18f, infoY, 8f, 0xFFCFCFCF.toInt(), font)
            NVGRenderer.text(line, 18f, infoY + 11f, 8f, lineColour, font)
            buttons.forEachIndexed { i, b ->
                val r = rects[i]
                val colour = when {
                    b.primary -> if (hovered == i) 0xFF4C8DF0.toInt() else 0xFF3A78D8.toInt()
                    hovered == i -> 0xFF3A3A3A.toInt()
                    else -> 0xFF262626.toInt()
                }
                NVGRenderer.rect(r[0], r[1], r[2], r[3], colour, 4f)
                // narrow windows: shrink the label rather than let it touch the edges
                val size = (8.5f * (r[2] - 12f) / NVGRenderer.textWidth(b.label, 8.5f, font)).coerceIn(6f, 8.5f)
                val tw = NVGRenderer.textWidth(b.label, size, font)
                NVGRenderer.text(b.label, r[0] + (r[2] - tw) / 2, r[1] + 8f - size / 2, size, 0xFFFFFFFF.toInt(), font)
            }
            NVGRenderer.pop()
        }
        bar = RouteTimeline.draw(ctx, 8, barTop, width - 16, route.frames.size, events, cursor, selection, background = false)
    }

    private fun frameInfo(tick: Int): String {
        val f = route.frames[tick]
        val keys = buildString {
            if (f.forward) append('W'); if (f.left) append('A'); if (f.backward) append('S'); if (f.right) append('D')
            if (f.jump) append(" jump"); if (f.sneak) append(" sneak"); if (f.attack) append(" click"); if (f.use) append(" use")
        }
        return "tick $tick  ${f.item ?: "empty"} (slot ${f.slot + 1})  ${keys.ifEmpty { "-" }}"
    }

    private fun tickAt(x: Double): Int {
        val u = ((x - bar.first) / (bar.last - bar.first).coerceAtLeast(1)).coerceIn(0.0, 1.0)
        return (u * route.frames.size).toInt().coerceIn(0, route.frames.lastIndex)
    }

    private fun onBar(y: Double) = y >= barTop && y <= barTop + RouteTimeline.HEIGHT

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        buttonAt(event.x(), event.y())?.let { if (event.button() == GLFW.GLFW_MOUSE_BUTTON_LEFT) buttons[it].action(); return true }
        if (!onBar(event.y())) return super.mouseClicked(event, doubleClick)
        val tick = tickAt(event.x())
        when (event.button()) {
            GLFW.GLFW_MOUSE_BUTTON_LEFT -> { cursor = tick; dragging = true }
            GLFW.GLFW_MOUSE_BUTTON_RIGHT -> if (markA == null || markB != null) { markA = tick; markB = null } else markB = tick
        }
        return true
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        if (dragging) { cursor = tickAt(event.x()); return true }
        return super.mouseDragged(event, dx, dy)
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        dragging = false
        return super.mouseReleased(event)
    }

    override fun mouseScrolled(x: Double, y: Double, scrollX: Double, scrollY: Double): Boolean {
        if (!onBar(y)) return super.mouseScrolled(x, y, scrollX, scrollY)
        step(if (scrollY > 0) -1 else 1)
        return true
    }

    private fun step(ticks: Int) { cursor = (cursor + ticks).coerceIn(0, route.frames.lastIndex) }

    override fun keyPressed(event: KeyEvent): Boolean {
        val big = if (event.hasShiftDown()) 20 else 1
        when (event.key()) {
            GLFW.GLFW_KEY_LEFT -> step(-big)
            GLFW.GLFW_KEY_RIGHT -> step(big)
            GLFW.GLFW_KEY_HOME -> cursor = 0
            GLFW.GLFW_KEY_END -> cursor = route.frames.lastIndex
            GLFW.GLFW_KEY_LEFT_BRACKET -> markA = cursor
            GLFW.GLFW_KEY_RIGHT_BRACKET -> markB = cursor
            GLFW.GLFW_KEY_Z -> if (event.hasControlDown()) undo() else return super.keyPressed(event)
            GLFW.GLFW_KEY_S -> if (event.hasControlDown()) save() else return super.keyPressed(event)
            else -> return super.keyPressed(event)
        }
        return true
    }

    override fun isPauseScreen() = false

    override fun removed() {
        if (recorder.editor === this) recorder.editor = null
        if (route != original && !saved) modMessage("Closed the editor for $routeName; unsaved changes discarded.")
    }

    /** The route in the world: path, the A-B part highlighted, and a player-sized box at the cursor. */
    fun renderWorld(ctx: LevelRenderContext) {
        if (worldOf !== route) { world = recorder.editorWorld(route); worldOf = route }
        val frames = world?.frames ?: return
        val points = frames.map { Vec3(it.x, it.y + 0.05, it.z) }
        ctx.drawLine(points, Colour.WHITE, false, 2f)
        selection?.let { s -> ctx.drawLine(points.subList(s.first, s.last + 1), Colour.YELLOW, false, 4f) }
        events.forEach { e ->
            val p = points.getOrNull(e.tick) ?: return@forEach
            ctx.drawWireFrameBox(AABB(p.x - 0.15, p.y, p.z - 0.15, p.x + 0.15, p.y + 0.3, p.z + 0.15), Colour.RGB(e.colour), 2f, false)
        }
        val f = frames[cursor.coerceAtMost(frames.lastIndex)]
        ctx.drawWireFrameBox(AABB(f.x - 0.3, f.y, f.z - 0.3, f.x + 0.3, f.y + 1.8, f.z + 0.3), Colour.CYAN, 3f, false)
        val yaw = Math.toRadians(f.yaw.toDouble())
        val pitch = Math.toRadians(f.pitch.toDouble())
        val eye = Vec3(f.x, f.y + 1.62, f.z)
        ctx.drawLine(listOf(eye, eye.add(-Math.sin(yaw) * Math.cos(pitch) * 1.5, -Math.sin(pitch) * 1.5, Math.cos(yaw) * Math.cos(pitch) * 1.5)), Colour.YELLOW, false, 2f)
    }
}
