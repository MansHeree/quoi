package quoi.module.impl.misc

import quoi.api.events.MouseEvent
import quoi.api.events.TickEvent
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.api.input.Keybinds
import quoi.module.Module
import quoi.utils.ChatUtils.modMessage

object TabOut : Module(
    "Tab Out",
    area = null,
    desc = "Tab out without the pause menu, and free the cursor so the mouse can't turn the camera."
) {
    private val noPauseMenu by switch("No pause menu", true, "Tabbing out of the game no longer opens the pause menu.")
    private val lockMessage by switch("Lock message", true)
    private val lockOnJoin by switch("Free mouse on join", false, "Starts with the mouse freed whenever you join a world or server.")
    private val lockKey by keybind("Toggle mouse lock", Keybinds.KEY_U, "Frees the cursor like tabbing out; the camera ignores the mouse until pressed again.").onPress {
        if (mc.gui.screen() != null || !enabled) return@onPress
        setLocked(!mouseLocked)
    }

    /** While true the cursor is released and mouse input never reaches the camera; mods can still rotate. */
    var mouseLocked = false
        private set

    private var savedPause: Boolean? = null

    init {
        on<TickEvent.End> {
            val options = mc.options
            if (noPauseMenu) {
                if (savedPause == null) savedPause = options.pauseOnLostFocus
                options.pauseOnLostFocus = false
            } else restorePause()

            // Closing a screen re-grabs the mouse; keep it free while locked.
            if (mouseLocked && mc.gui.screen() == null && mc.mouseHandler.isMouseGrabbed) mc.mouseHandler.releaseMouse()
        }

        on<quoi.api.events.WorldEvent.Change> { if (enabled && lockOnJoin && !mouseLocked) setLocked(true) }

        on<MouseEvent.Move>(Priority.HIGHEST) {
            if (mouseLocked && mc.gui.screen() == null) cancel()
        }

        // A click in the window would grab the mouse again (and attack/use); swallow it while locked.
        on<MouseEvent.Click>(Priority.HIGHEST) {
            if (mouseLocked && mc.gui.screen() == null) cancel()
        }
    }

    fun setLocked(locked: Boolean) {
        mouseLocked = locked
        if (locked) mc.mouseHandler.releaseMouse()
        else if (mc.gui.screen() == null && mc.isWindowActive) mc.mouseHandler.grabMouse()
        if (lockMessage) modMessage(if (locked) "Mouse &cfreed&r: camera ignores the mouse. Press the key again to take it back." else "Mouse &acaptured&r.")
    }

    private fun restorePause() {
        savedPause?.let { mc.options.pauseOnLostFocus = it }
        savedPause = null
    }

    override fun onDisable() {
        restorePause()
        if (mouseLocked) setLocked(false)
    }
}
