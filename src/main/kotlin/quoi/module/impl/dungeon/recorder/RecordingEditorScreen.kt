//~ gui_extraction
package quoi.module.impl.dungeon.recorder

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.KeyEvent
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import quoi.api.colour.Colour
import quoi.utils.ChatUtils.modMessage
import quoi.utils.render.drawFilledBox
import quoi.utils.render.drawLine
import quoi.utils.render.drawText
import quoi.utils.render.drawWireFrameBox
import quoi.utils.ui.data.Radii
import quoi.utils.ui.rendering.UIRenderer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import quoi.api.input.Keybinds

/**
 * Timeline editor for one saved recording, drawn over the world so you see the route and every action where it happened.
 * Click an action (on the bar, in the list or with Up/Down) to delete or move it, drag on the bar to select a stretch,
 * add clicks, swaps and secret marks at the playhead, or start playing or re-recording from the playhead. Nothing is
 * written until Save.
 */
internal class RecordingEditorScreen(
    private val recorder: MovementRecorder,
    private val routeName: String,
    private val original: BossRecording,
) : Screen(Component.literal("Recording editor")) {
    private var route = original
    private val undoStack = ArrayDeque<BossRecording>()
    private val redoStack = ArrayDeque<BossRecording>()
    private var actions = RecordingEdits.actions(route)
    private var cursor = 0
    private var selected: RouteAction? = null
    private var range: IntRange? = null
    private var dragging = false
    private var pressX = 0.0
    private var pressTick = 0
    private var listScroll = 0
    private var addMenu = false
    private var saved = false
    private var bar = 0..1
    private var status = "Click an action to select it. Drag on the bar to select a stretch. Add puts things at the white playhead."
    private var statusColour = MUTED
    private var world: BossRecording? = null
    private var worldOf: BossRecording? = null
    private var targets: Map<Int, BlockPos> = emptyMap()

    private class Btn(val label: String, val tip: String, val x: Float, val y: Float, val w: Float, val h: Float,
                      val enabled: Boolean = true, val primary: Boolean = false, val action: () -> Unit) {
        fun hit(mx: Double, my: Double) = mx >= x && mx <= x + w && my >= y && my <= y + h
    }

    private companion object {
        const val MUTED = 0xFF8C8C8C.toInt()
        const val GOOD = 0xFF77DD77.toInt()
        const val BAD = 0xFFFF7766.toInt()
        const val CARD = 0xFA141414.toInt()
        const val ROW = 12
        const val LIST_W = 200
    }

    // ---- layout (GUI pixels)
    private val cardHeight = 16 + RouteTimeline.HEIGHT + 24 + 26
    private val cardTop get() = height - 8 - cardHeight
    private val barTop get() = cardTop + 14
    private val listX get() = width - 8 - LIST_W
    // The list sits just above the card and grows upwards with the actions (at least 6 rows), up to the top of the screen.
    private val listBottom get() = cardTop - 6
    private val visibleRows get() = minOf(actions.size.coerceAtLeast(6), ((listBottom - 8 - 18 - 26) / ROW).coerceAtLeast(0))
    private val listTop get() = listBottom - 26 - visibleRows * ROW - 18
    private val listRowsTop get() = listTop + 18

    private fun buttons(): List<Btn> {
        val y = (cardTop + cardHeight - 24).toFloat()
        val specs = listOf<Triple<String, String, () -> Unit>>(
            Triple("Play here", "Play from the playhead: walk within 4 blocks of the cyan box first.") { play(false) },
            Triple("Re-record here", "Keep the route up to the playhead, walk to it, and record a new ending from there.") { play(true) },
            Triple("Add", "Add a click, item swap or secret mark at the playhead.") { addMenu = !addMenu },
            Triple("Delete", "Delete the selected action, or the selected stretch (Del).", ::deleteSelection),
            Triple("Remove idle", "Shorten every stretch of standing still (0.5 s or more) to 0.1 s.", ::removeIdle),
            Triple("Undo", "Undo the last edit (Ctrl+Z).", ::undo),
            Triple("Redo", "Redo (Ctrl+Y).", ::redo),
            Triple("Save", "Write the recording; a backup is kept (Ctrl+S).", ::save),
            Triple("Close", "Close; unsaved changes are discarded (Esc).", ::onClose),
        )
        val gap = 4f
        val w = (width - 32f - gap * (specs.size - 1)) / specs.size
        return specs.mapIndexed { i, (label, tip, action) ->
            val enabled = when (label) {
                "Delete" -> selected != null || range != null
                "Undo" -> undoStack.isNotEmpty()
                "Redo" -> redoStack.isNotEmpty()
                "Save" -> route != original
                else -> true
            }
            Btn(label, tip, 16f + i * (w + gap), y, w, 16f, enabled, label == "Save", action)
        }
    }

    private fun addMenuButtons(): List<Btn> {
        if (!addMenu) return emptyList()
        val anchor = buttons().first { it.label == "Add" }
        val columns = listOf(AddKind.entries.take(5), AddKind.entries.drop(5))
        val colW = 84f
        val rows = columns.maxOf { it.size }
        val top = anchor.y - 6f - rows * 14f
        return columns.flatMapIndexed { c, kinds ->
            kinds.mapIndexed { r, kind ->
                Btn(kind.label, "Add ${kind.label.lowercase()} at ${RouteTimeline.seconds(cursor)} s.", anchor.x + c * (colW + 4f), top + r * 14f, colW, 13f) { add(kind) }
            }
        }
    }

    private fun actionButtons(): List<Btn> {
        val a = selected ?: return emptyList()
        val y = (listBottom - 21).toFloat()
        val w = (LIST_W - 16f - 8f) / 3
        val x = listX + 8f
        return listOf(
            Btn("< 1 tick", "Move it a tick earlier (Ctrl+Left).", x, y, w, 15f, !a.moves) { move(-1) },
            Btn("Delete", "Delete this action (Del).", x + w + 4f, y, w, 15f, !a.moves) { deleteSelection() },
            Btn("1 tick >", "Move it a tick later (Ctrl+Right).", x + 2 * (w + 4f), y, w, 15f, !a.moves) { move(1) },
        )
    }

    private fun allButtons() = addMenuButtons() + buttons() + actionButtons()

    // ---- editing

    private fun say(text: String, colour: Int) { status = text; statusColour = colour }

    private fun apply(message: String, result: Result<BossRecording>, reselect: ((List<RouteAction>) -> RouteAction?)? = null) {
        val next = result.getOrElse { return say(it.message ?: "Can't do that.", BAD) }
        if (next == route) return say("Nothing changed.", BAD)
        if (!BossReplayChecks.validate(next)) return say("That would make the recording invalid.", BAD)
        undoStack.addLast(route)
        if (undoStack.size > 100) undoStack.removeFirst()
        redoStack.clear()
        set(next)
        if (reselect != null) selected = reselect(actions)
        say(message, GOOD)
    }

    private fun set(next: BossRecording) {
        route = next
        actions = RecordingEdits.actions(route)
        cursor = cursor.coerceIn(0, route.frames.lastIndex)
        range = range?.let { r -> r.first.coerceAtMost(route.frames.lastIndex)..r.last.coerceAtMost(route.frames.lastIndex) }
        selected = selected?.let { s -> actions.firstOrNull { it.kind == s.kind && it.tick == s.tick } }
    }

    private fun deleteSelection() {
        range?.let { r ->
            range = null
            return apply("Deleted ${RouteTimeline.seconds(r.last + 1 - r.first)} s.", RecordingEdits.deleteRange(route, r.first, r.last))
        }
        val a = selected ?: return say("Select an action or drag a stretch on the bar first.", BAD)
        apply("Deleted ${a.name} at ${RouteTimeline.seconds(a.tick)} s.", RecordingEdits.delete(route, a)) { list -> list.firstOrNull { it.tick >= a.tick } }
    }

    private fun move(delta: Int) {
        val a = selected ?: return say("Select an action first.", BAD)
        apply("Moved ${a.name} to ${RouteTimeline.seconds(a.tick + delta)} s.", RecordingEdits.move(route, a, delta)) { list ->
            list.firstOrNull { it.kind == a.kind && it.tick == a.tick + delta }
        }
        selected?.let { cursor = it.tick }
    }

    private fun add(kind: AddKind) {
        addMenu = false
        apply("Added ${kind.label.lowercase()} at ${RouteTimeline.seconds(cursor)} s.", RecordingEdits.add(route, cursor, kind)) { list ->
            list.firstOrNull { it.tick == cursor && it.kind != ActionKind.JUMP }
        }
    }

    private fun removeIdle() {
        val (next, removed) = RecordingEdits.removeIdle(route)
        if (removed == 0) return say("No standing-still stretches of 0.5 s or more.", BAD)
        apply("Removed ${RouteTimeline.seconds(removed)} s of standing still.", Result.success(next))
    }

    private fun undo() {
        val previous = undoStack.removeLastOrNull() ?: return say("Nothing to undo.", BAD)
        redoStack.addLast(route)
        set(previous)
        say("Undone.", GOOD)
    }

    private fun redo() {
        val next = redoStack.removeLastOrNull() ?: return say("Nothing to redo.", BAD)
        undoStack.addLast(route)
        set(next)
        say("Redone.", GOOD)
    }

    private fun save() {
        if (route == original) return say("No changes to save.", BAD)
        if (recorder.editorSave(routeName, original, route)) { saved = true; onClose() }
    }

    private fun play(rerecord: Boolean) {
        val target = world?.frames?.getOrNull(cursor)
        val player = minecraft.player
        if (target == null || player == null) return say("Go into the room this route was recorded in first.", BAD)
        val distance = BossReplayChecks.distance(target, player.x, player.y, player.z)
        if (distance > 4.0 || abs(player.y - target.y) > 0.5)
            return say(String.format(Locale.ROOT, "Stand within 4 blocks of the cyan box, on its level (%.1f blocks away).", distance), BAD)
        // Plays the edited version; unsaved edits aren't lost by re-recording, which saves them with the new ending.
        saved = true
        onClose()
        recorder.editorPlay(routeName, route, cursor, rerecord)
    }

    private fun select(a: RouteAction?) {
        selected = a
        range = null
        addMenu = false
        a ?: return
        cursor = a.tick
        val i = actions.indexOf(a)
        if (i < listScroll) listScroll = i
        if (i >= listScroll + visibleRows) listScroll = i - visibleRows + 1
    }

    // ---- drawing

    override fun extractBackground(ctx: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, deltaTicks: Float) {}

    override fun extractRenderState(ctx: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, deltaTicks: Float) {
        //? if >=26.4 {
        /*val mouseX = ctx.mouseX()
        val mouseY = ctx.mouseY()
        *///?}
        if (worldOf !== route) { world = recorder.editorWorld(route); worldOf = route; targets = computeTargets() }
        val buttons = allButtons()
        val hovered = buttons.firstOrNull { it.hit(mouseX.toDouble(), mouseY.toDouble()) }
        val line = hovered?.tip ?: status
        val lineColour = if (hovered != null) MUTED else statusColour
        val where = if (route.floor == RoomFrames.ROOM) route.phase else "${route.floor} ${route.phase}"
        val info = info()
        val top = cardTop.toFloat()
        val w = width.toFloat()
        val font = UIRenderer.defaultFont
        val scale = minecraft.window.guiScale.toFloat()
        val rowsShown = visibleRows
        val rows = actions.drop(listScroll).take(rowsShown)
        val hoverRow = if (mouseX in listX..(listX + LIST_W) && mouseY in listRowsTop until listRowsTop + rowsShown * ROW) (mouseY - listRowsTop) / ROW else -1
        val lx = listX.toFloat()
        val lt = listTop.toFloat()
        val lh = (listBottom - listTop).toFloat()
        val rowsTop = listRowsTop.toFloat()
        val listFoot = listBottom.toFloat()
        val chosen = selected
        val menu = addMenuButtons()
        val unsaved = route != original

        UIRenderer.frame(ctx) {
            UIRenderer.push()
            UIRenderer.scale(scale, scale)
            // bottom card
            UIRenderer.dropShadow(8f, top, w - 16f, cardHeight.toFloat(), 12f, 2f, Radii(8f, 8f, 8f, 8f))
            UIRenderer.rect(8f, top, w - 16f, cardHeight.toFloat(), CARD, 8f)
            UIRenderer.text(routeName, 18f, top + 6f, 10f, 0xFFFFFFFF.toInt(), font)
            UIRenderer.text(where, 18f + UIRenderer.textWidth(routeName, 10f, font) + 8f, top + 7f, 8.5f, MUTED, font)
            if (unsaved) {
                val text = "unsaved"
                UIRenderer.text(text, w - 18f - UIRenderer.textWidth(text, 8.5f, font), top + 7f, 8.5f, 0xFFF5923E.toInt(), font)
            }
            val infoY = top + 14f + RouteTimeline.HEIGHT + 1f
            UIRenderer.text(info, 18f, infoY, 8f, 0xFFCFCFCF.toInt(), font)
            UIRenderer.text(line, 18f, infoY + 11f, 8f, lineColour, font)

            // action list
            if (rowsShown > 0) {
                UIRenderer.dropShadow(lx, lt, LIST_W.toFloat(), lh, 12f, 2f, Radii(8f, 8f, 8f, 8f))
                UIRenderer.rect(lx, lt, LIST_W.toFloat(), lh, CARD, 8f)
                UIRenderer.text("Actions", lx + 10f, lt + 6f, 9f, 0xFFFFFFFF.toInt(), font)
                val count = "${actions.size}"
                UIRenderer.text(count, lx + LIST_W - 10f - UIRenderer.textWidth(count, 8f, font), lt + 7f, 8f, MUTED, font)
                UIRenderer.pushScissor(lx, rowsTop, LIST_W.toFloat(), rowsShown * ROW.toFloat())
                rows.forEachIndexed { i, a ->
                    val ry = rowsTop + i * ROW
                    if (a == chosen) UIRenderer.rect(lx + 4f, ry, LIST_W - 8f, ROW.toFloat(), 0xFF2E3A4E.toInt(), 3f)
                    else if (i == hoverRow) UIRenderer.rect(lx + 4f, ry, LIST_W - 8f, ROW.toFloat(), 0xFF242424.toInt(), 3f)
                    UIRenderer.text(RouteTimeline.seconds(a.tick), lx + 10f, ry + 2.5f, 7.5f, MUTED, font)
                    UIRenderer.circle(lx + 34f, ry + 6f, 2.5f, a.marker)
                    UIRenderer.text(a.name, lx + 41f, ry + 2f, 8f, a.colour, font)
                    UIRenderer.text(a.detail, lx + 41f + UIRenderer.textWidth(a.name, 8f, font) + 6f, ry + 2.5f, 7.5f, MUTED, font)
                }
                UIRenderer.popScissor()
                if (actions.size > rowsShown) {
                    val trackH = rowsShown * ROW.toFloat()
                    val thumbH = (trackH * rowsShown / actions.size).coerceAtLeast(10f)
                    val thumbY = rowsTop + (trackH - thumbH) * listScroll / (actions.size - rowsShown).coerceAtLeast(1)
                    UIRenderer.rect(lx + LIST_W - 4f, thumbY, 2f, thumbH, 0xFF555555.toInt(), 1f)
                }
                if (chosen == null) UIRenderer.text("Select an action to move or delete it.", lx + 10f, listFoot - 17f, 7.5f, MUTED, font)
            }

            UIRenderer.pop()
        }
        bar = RouteTimeline.draw(ctx, 8, barTop, width - 16, route.frames.size, actions, cursor, range, background = false, selected = selected)
        // Buttons and the Add menu go on top of the timeline.
        UIRenderer.frame(ctx) {
            UIRenderer.push()
            UIRenderer.scale(scale, scale)
            if (menu.isNotEmpty()) {
                val x0 = menu.minOf { it.x } - 4f; val y0 = menu.minOf { it.y } - 4f
                val x1 = menu.maxOf { it.x + it.w } + 4f; val y1 = menu.maxOf { it.y + it.h } + 4f
                UIRenderer.dropShadow(x0, y0, x1 - x0, y1 - y0, 10f, 2f, Radii(6f, 6f, 6f, 6f))
                UIRenderer.rect(x0, y0, x1 - x0, y1 - y0, 0xFF1C1C1C.toInt(), 6f)
            }
            buttons.forEach { b ->
                val colour = when {
                    !b.enabled -> 0xFF1E1E1E.toInt()
                    b.primary -> if (b === hovered) 0xFF4C8DF0.toInt() else 0xFF3A78D8.toInt()
                    b === hovered -> 0xFF3A3A3A.toInt()
                    else -> 0xFF262626.toInt()
                }
                UIRenderer.rect(b.x, b.y, b.w, b.h, colour, 4f)
                val max = if (b.h < 15f) 7.5f else 8.5f
                val size = (max * (b.w - 10f) / UIRenderer.textWidth(b.label, max, font)).coerceIn(6f, max)
                val tw = UIRenderer.textWidth(b.label, size, font)
                UIRenderer.text(b.label, b.x + (b.w - tw) / 2, b.y + b.h / 2 - size / 2, size, if (b.enabled) 0xFFFFFFFF.toInt() else 0xFF5A5A5A.toInt(), font)
            }
            UIRenderer.pop()
        }
    }

    private fun info(): String {
        range?.let { r -> return "Selected ${RouteTimeline.seconds(r.first)} - ${RouteTimeline.seconds(r.last + 1)} s (${RouteTimeline.seconds(r.last + 1 - r.first)} s)" }
        selected?.let { a ->
            val held = if (a.end > a.tick) "  held ${a.end - a.tick + 1} ticks" else ""
            return "${a.name} at ${RouteTimeline.seconds(a.tick)} s  ${a.detail}$held${if (a.moves) "  (moves you: re-record to change)" else ""}"
        }
        val f = route.frames[cursor]
        val keys = buildString {
            if (f.forward) append('W'); if (f.left) append('A'); if (f.backward) append('S'); if (f.right) append('D')
            if (f.jump) append(" jump"); if (f.sneak) append(" sneak"); if (f.sprint) append(" sprint")
        }
        return "${RouteTimeline.seconds(cursor)} s  tick $cursor   slot ${f.slot + 1}: ${RecordingEdits.itemName(f.item)}   ${keys.ifEmpty { "standing" }}"
    }

    // ---- input

    private fun tickAt(x: Double): Int {
        val u = ((x - bar.first) / (bar.last - bar.first).coerceAtLeast(1)).coerceIn(0.0, 1.0)
        return (u * route.frames.size).toInt().coerceIn(0, route.frames.lastIndex)
    }

    private fun xOf(tick: Int) = bar.first + (bar.last - bar.first) * tick.toDouble() / route.frames.size.coerceAtLeast(1)

    private fun onBar(x: Double, y: Double) = y >= barTop && y <= barTop + RouteTimeline.HEIGHT && x >= bar.first - 4 && x <= bar.last + 4

    private fun inList(x: Double, y: Double) = x >= listX && x <= listX + LIST_W && y >= listTop && y <= listBottom

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val mx = event.x(); val my = event.y()
        //? if >=26.3 {
        /*if (quoi.api.input.Mouse.normalizeButton(event.button()) != 0) return super.mouseClicked(event, doubleClick)
        *///?} else {
        if (event.button() != 0) return super.mouseClicked(event, doubleClick)
        //?}
        allButtons().firstOrNull { it.hit(mx, my) }?.let { b ->
            if (b.enabled) b.action() else say(b.tip, MUTED)
            return true
        }
        addMenu = false
        if (inList(mx, my)) {
            if (my >= listRowsTop && my < listRowsTop + visibleRows * ROW) actions.getOrNull(listScroll + ((my - listRowsTop) / ROW).toInt())?.let(::select)
            return true
        }
        if (!onBar(mx, my)) return super.mouseClicked(event, doubleClick)
        // A marker within a few pixels selects that action; anywhere else moves the playhead or starts a selection.
        val near = actions.minByOrNull { abs(xOf(it.tick) - mx) }?.takeIf { abs(xOf(it.tick) - mx) <= 3.5 && my >= barTop + RouteTimeline.HEIGHT - 20 }
        if (near != null) { select(near); return true }
        selected = null
        range = null
        cursor = tickAt(mx)
        pressX = mx
        pressTick = cursor
        dragging = true
        return true
    }

    override fun mouseDragged(event: MouseButtonEvent, dx: Double, dy: Double): Boolean {
        if (!dragging) return super.mouseDragged(event, dx, dy)
        cursor = tickAt(event.x())
        if (abs(event.x() - pressX) > 3) range = minOf(pressTick, cursor)..maxOf(pressTick, cursor)
        return true
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        dragging = false
        return super.mouseReleased(event)
    }

    override fun mouseScrolled(x: Double, y: Double, scrollX: Double, scrollY: Double): Boolean {
        if (inList(x, y)) {
            listScroll = (listScroll - scrollY.toInt().coerceIn(-1, 1) * 3).coerceIn(0, (actions.size - visibleRows).coerceAtLeast(0))
            return true
        }
        if (!onBar(x, y)) return super.mouseScrolled(x, y, scrollX, scrollY)
        step(if (scrollY > 0) -1 else 1)
        return true
    }

    private fun step(ticks: Int) { cursor = (cursor + ticks).coerceIn(0, route.frames.lastIndex) }

    override fun keyPressed(event: KeyEvent): Boolean {
        val ctrl = event.hasControlDown()
        val big = if (event.hasShiftDown()) 20 else 1
        val index = selected?.let { actions.indexOf(it) } ?: -1
        when (event.key()) {
            Keybinds.KEY_LEFT -> if (ctrl && selected != null) move(-1) else step(-big)
            Keybinds.KEY_RIGHT -> if (ctrl && selected != null) move(1) else step(big)
            Keybinds.KEY_UP -> select(if (index >= 0) actions.getOrNull(index - 1) ?: actions[index] else actions.lastOrNull { it.tick <= cursor } ?: actions.firstOrNull())
            Keybinds.KEY_DOWN -> select(if (index >= 0) actions.getOrNull(index + 1) ?: actions[index] else actions.firstOrNull { it.tick >= cursor })
            Keybinds.KEY_HOME -> cursor = 0
            Keybinds.KEY_END -> cursor = route.frames.lastIndex
            Keybinds.KEY_DELETE, Keybinds.KEY_BACKSPACE -> deleteSelection()
            Keybinds.KEY_Z -> if (ctrl) { if (event.hasShiftDown()) redo() else undo() } else return super.keyPressed(event)
            Keybinds.KEY_Y -> if (ctrl) redo() else return super.keyPressed(event)
            Keybinds.KEY_S -> if (ctrl) save() else return super.keyPressed(event)
            Keybinds.KEY_ESCAPE -> when {
                addMenu -> addMenu = false
                selected != null || range != null -> { selected = null; range = null }
                else -> return super.keyPressed(event)
            }
            else -> return super.keyPressed(event)
        }
        return true
    }

    override fun isPauseScreen() = false

    override fun removed() {
        if (recorder.editor === this) recorder.editor = null
        if (route != original && !saved) modMessage("Closed the editor for $routeName; unsaved changes discarded.")
    }

    // ---- world

    private fun eye(f: BossFrame) = Vec3(f.x, f.y + if (f.sneak) 1.27 else 1.62, f.z)
    private fun look(f: BossFrame): Vec3 {
        val yaw = Math.toRadians(f.yaw.toDouble()); val pitch = Math.toRadians(f.pitch.toDouble())
        return Vec3(-sin(yaw) * cos(pitch), -sin(pitch), cos(yaw) * cos(pitch))
    }

    /** The block each click aimed at, and where each warp landed. */
    private fun computeTargets(): Map<Int, BlockPos> {
        val frames = world?.frames ?: return emptyMap()
        val level = minecraft.level ?: return emptyMap()
        val player = minecraft.player ?: return emptyMap()
        val teleports = BossReplayChecks.teleportTicks(frames)
        val out = mutableMapOf<Int, BlockPos>()
        actions.forEach { a ->
            val f = frames.getOrNull(a.tick) ?: return@forEach
            when (a.kind) {
                ActionKind.ETHERWARP, ActionKind.AOTV, ActionKind.PEARL, ActionKind.BONZO -> teleports.firstOrNull { it - a.tick in 0..10 }?.let { t ->
                    val land = frames[t]
                    out[a.tick] = BlockPos.containing(land.x, land.y - 0.5, land.z)
                }
                ActionKind.INTERACT, ActionKind.SECRET, ActionKind.CLICK, ActionKind.MINE, ActionKind.SUPERBOOM, ActionKind.USE -> {
                    if (a.input == RouteAction.Input.NONE) return@forEach
                    val from = eye(f)
                    val hit = level.clip(ClipContext(from, from.add(look(f).scale(5.0)), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
                    if (hit.type == HitResult.Type.BLOCK) out[a.tick] = hit.blockPos
                }
                else -> {}
            }
        }
        return out
    }

    private fun faded(c: Int, alpha: Int) = Colour.RGB((c and 0xFFFFFF) or (alpha shl 24))

    /** The route in the world: path, the selected stretch, every action as a waypoint with its target, and you at the playhead. */
    fun renderWorld(ctx: LevelRenderContext) {
        val frames = world?.frames ?: return
        val points = frames.map { Vec3(it.x, it.y + 0.05, it.z) }
        ctx.drawLine(points, Colour.RGB(255, 255, 255, 0.7f), false, 2f)
        range?.let { r -> ctx.drawLine(points.subList(r.first, (r.last + 1).coerceAtMost(points.size)), Colour.YELLOW, false, 4f) }
        actions.forEach { a ->
            val p = points.getOrNull(a.tick) ?: return@forEach
            val isSelected = a == selected
            val s = if (isSelected) 0.22 else 0.12
            ctx.drawFilledBox(AABB(p.x - s, p.y, p.z - s, p.x + s, p.y + s * 2, p.z + s), faded(a.marker, if (isSelected) 0xE0 else 0x90), false)
            targets[a.tick]?.let { b ->
                ctx.drawWireFrameBox(AABB(b), faded(a.colour, if (isSelected) 0xFF else 0xA0), if (isSelected) 4f else 2f, false)
                if (isSelected) ctx.drawLine(listOf(eye(frames[a.tick]), Vec3.atCenterOf(b)), faded(a.colour, 0xC0), false, 2f)
            }
            if (a.label.isNotEmpty() || isSelected)
                ctx.drawText(Component.literal(a.name), p.add(0.0, if (isSelected) 0.75 else 0.5, 0.0), faded(a.colour, 0xFF), scale = if (isSelected) 0.7f else 0.45f, depth = false)
        }
        val f = frames[cursor.coerceAtMost(frames.lastIndex)]
        ctx.drawWireFrameBox(AABB(f.x - 0.3, f.y, f.z - 0.3, f.x + 0.3, f.y + 1.8, f.z + 0.3), Colour.CYAN, 3f, false)
        val e = eye(f)
        ctx.drawLine(listOf(e, e.add(look(f).scale(1.5))), Colour.YELLOW, false, 2f)
    }
}
