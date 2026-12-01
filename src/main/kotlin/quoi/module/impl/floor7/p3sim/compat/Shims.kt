package quoi.module.impl.floor7.p3sim.compat

import quoi.module.settings.impl.SelectorComponent
import quoi.module.settings.impl.SliderComponent
import quoi.module.settings.impl.SwitchComponent

// The names the P3 sim was written against, on quoi's own pieces: its settings are quoi's (in quoi's menu and config).

/** A dungeon class by the sim's own names (its files and saved runs use them). */
enum class DungeonClass(val defaultQuadrant: Int, val priority: Int) {
    ARCHER(0, 2), BERSERK(1, 0), HEALER(2, 2), MAGE(3, 2), TANK(3, 1), UNKNOWN(0, 0);

    /** quoi's own class of the same name. */
    val quoiClass: quoi.api.skyblock.dungeon.enums.DungeonClass
        get() = quoi.api.skyblock.dungeon.enums.DungeonClass.entries.firstOrNull { it.name.equals(name, true) }
            ?: quoi.api.skyblock.dungeon.enums.DungeonClass.Unknown
}

/** A party member as the sim lists one (its leap order). */
data class DungeonPlayer(val name: String, val clazz: DungeonClass, val clazzLvl: Int = 50, val skin: Any? = null)

typealias BooleanSetting = SwitchComponent

typealias NumberSetting<E> = SliderComponent<E>
fun NumberSetting(name: String, default: Int, range: IntRange, increment: Int = 1, unit: String = "", desc: String = "") =
    SliderComponent(name, default, range.first, range.last, increment, desc, unit)
fun NumberSetting(name: String, default: Double, range: ClosedFloatingPointRange<Double>, increment: Double = 1.0, unit: String = "", desc: String = "") =
    SliderComponent(name, default, range.start, range.endInclusive, increment, desc, unit)

typealias SelectorSetting<T> = SelectorComponent<T>
inline fun <reified E : Enum<E>> SelectorSetting(name: String, default: E, desc: String = "") =
    SelectorComponent(name, default, enumValues<E>().toList(), desc)
