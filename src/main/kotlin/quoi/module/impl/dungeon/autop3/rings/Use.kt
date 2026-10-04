package quoi.module.impl.dungeon.autop3.rings

import net.minecraft.client.player.LocalPlayer
import quoi.QuoiMod.mc
import quoi.api.colour.Colour
import quoi.config.TypeName
import quoi.module.impl.dungeon.autop3.P3Rotations
import quoi.module.impl.dungeon.autop3.AutoP3
import quoi.utils.Scheduler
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
        P3Rotations.turnTo(yaw, pitch)
        val swap = SwapManager.swapById(item)
        if (!swap.success && !swap.already) return
        if (!swap.already) Scheduler.wait(1)
        if (mc.player === player && player.mainHandItem.skyblockId.equals(item, true)) {
            AutoP3.trace("use item=$item yaw=$yaw pitch=$pitch")
            player.useItem(yaw, pitch)
        }
    }

    override fun feedbackMessage() = "Use $item ${yaw.toInt()} ${pitch.toInt()}!"
}
