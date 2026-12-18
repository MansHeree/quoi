package quoi.module.impl.floor7.p3sim

import com.google.gson.JsonObject

/** A lag preset's measured losses, as a lag data file has them (good, typical and bad runs, and a high slot). */
class LagTier(
    val good: Double,
    val typical: Double,
    val bad: Double,
    val mean: Double?,
    val slotOver200: Double?,
    val slotMultiplier: Double?
)

/** Lag data downloaded alongside: none in quoi, so the presets' own numbers and the default freeze shape are used. */
object Packs {
    class LagPack(val tiers: Map<String, LagTier>?, val raw: JsonObject?)
    class RunState(val lag: LagPack?)
    class Current(val runstate: RunState?)
    val current: Current? = null
}
