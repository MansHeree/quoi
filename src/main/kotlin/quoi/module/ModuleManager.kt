package quoi.module

import com.mojang.blaze3d.platform.InputConstants
import quoi.QuoiMod.logger
import quoi.QuoiMod.mc
import quoi.api.events.GuiEvent
import quoi.api.events.KeyEvent
import quoi.api.events.MouseEvent
import quoi.api.events.core.EventListener
import quoi.api.events.core.on
import quoi.api.input.Keyboard
import quoi.module.settings.impl.KeybindComponent
import quoi.module.settings.impl.bindsFor

object ModuleManager : EventListener {
    val modules = mutableListOf<Module>()

    fun initialise(classNames: List<String>) {
        val classLoader = Module::class.java.classLoader
        classNames.forEach { className ->
            val clazz = Class.forName(className, true, classLoader).asSubclass(Module::class.java)
            modules += clazz.getField("INSTANCE").get(null) as Module
        }

        modules.forEach { module ->
            module.keybinding.let {
                module.register(KeybindComponent("Key bind", it, desc = "Toggles the module"))
            }
        }

        logger.info("Loaded ${modules.size} modules.")

        on<KeyEvent.Press> { invokeKeybind(Keyboard.key(key), true) }
        on<KeyEvent.Release> { invokeKeybind(Keyboard.key(key), false) }
        on<MouseEvent.Click> { invokeKeybind(key, state) }

        on<GuiEvent.Key.Press> { invokeKeybind(Keyboard.key(key), true) }
        on<GuiEvent.Key.Release> { invokeKeybind(Keyboard.key(key), false) }
        on<GuiEvent.Click> { invokeKeybind(key, state) }
    }

    private fun invokeKeybind(key: InputConstants.Key, pressed: Boolean) {
        if (key == InputConstants.UNKNOWN) return

        val binds = modules.flatMap { it.settings.filterIsInstance<KeybindComponent>() }.map { it.value }
        if (!pressed) return binds.forEach { it.release(key) }

        val held = Keyboard.modifierKeys.filterTo(HashSet()) { it != key && Keyboard.isKeyDown(it) }
        val playing = mc.gui.screen() == null
        val moving = if (playing) setOf(mc.options.keyShift.key, mc.options.keySprint.key) else emptySet()
        bindsFor(binds.filter { it.key == key }, held, moving) { it.modifiers }.forEach { it.press() }
    }

    fun getModuleByName(name: String?): Module? = modules.firstOrNull { it.name.equals(name, true) }
        ?: modules.firstOrNull { it.jsonName.equals(name, true) }
}
