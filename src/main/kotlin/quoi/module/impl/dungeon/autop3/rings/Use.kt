package quoi.module.impl.dungeon.autop3.rings

import net.minecraft.client.player.LocalPlayer
import quoi.QuoiMod.mc
import quoi.api.colour.Colour
import quoi.api.events.core.wait
import quoi.config.TypeName
import quoi.module.impl.dungeon.autop3.AutoP3
import quoi.module.impl.dungeon.autop3.P3Rotations
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.player.PlayerUtils.useItem
import quoi.utils.skyblock.player.SwapManager

@TypeName("use")
class UseAction(val yaw: Float = 0f, val pitch: Float = 0f, val item: String = "") : P3Action {
    override val colour get() = Colour.MAGENTA

    @Transient
    override val priority = 50

    override suspend fun execute(player: LocalPlayer) {
        if (item.isEmpty()) return
        val ids = quoi.module.impl.dungeon.autop3.P3ItemIds.alternatives(item)
        P3Rotations.withItemAim(yaw, pitch) {
            var swap = SwapManager.swapById(*ids)
            if (swap == quoi.utils.skyblock.player.SwapResult.TOO_FAST) {
                quoi.module.impl.dungeon.autop3.AutoP3.wait(1)
                swap = SwapManager.swapById(*ids)
            }
            AutoP3.trace("item-swap requested=$item result=$swap held=${player.mainHandItem.skyblockId}")
            if (!swap.success) return@withItemAim
            if (!swap.already) quoi.module.impl.dungeon.autop3.AutoP3.wait(1)
            val held = player.mainHandItem.skyblockId
            if (mc.player === player && ids.any { it.equals(held, true) }) {
                AutoP3.trace("use item=$held yaw=$yaw pitch=$pitch")
                player.useItem(yaw, pitch)
            } else AutoP3.trace("use-skipped requested=$item held=$held playerChanged=${mc.player !== player}")
        }
    }

    override fun feedbackMessage() = "Use $item ${yaw.toInt()} ${pitch.toInt()}!"
}
