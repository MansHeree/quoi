package quoi.module.impl.dungeon.autop3.rings

import net.minecraft.client.player.LocalPlayer
import quoi.QuoiMod.mc
import quoi.api.colour.Colour
import quoi.config.TypeName
import quoi.module.impl.dungeon.autop3.AutoP3
import quoi.api.events.core.wait
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.player.PlayerUtils.useItem
import quoi.utils.skyblock.player.SwapManager

@TypeName("leap")
class LeapAction : P3Action {
    override val colour get() = Colour.MAGENTA
    @Transient
    override val priority = 50

    override suspend fun execute(player: LocalPlayer) {
        val swap = SwapManager.swapById("INFINITE_SPIRIT_LEAP", "SPIRIT_LEAP")
        if (!swap.success && !swap.already) return
        if (!swap.already) quoi.module.impl.dungeon.autop3.AutoP3.wait(1)
        if (mc.player !== player || player.mainHandItem.skyblockId !in listOf("INFINITE_SPIRIT_LEAP", "SPIRIT_LEAP")) return
        AutoP3.trace("open-leap-menu")
        player.useItem()
    }

    override fun feedbackMessage() = "Open Spirit Leap menu"
}
