package quoi.module.impl.dungeon.autop3.rings

import net.minecraft.client.player.LocalPlayer
import quoi.QuoiMod.mc
import quoi.api.colour.Colour
import quoi.api.events.core.wait
import quoi.config.TypeName
import quoi.module.impl.dungeon.autop3.AutoP3
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.player.LeapItem
import quoi.utils.skyblock.player.LeapManager
import quoi.utils.skyblock.player.PlayerUtils.useItem
import quoi.utils.skyblock.player.SwapManager

@TypeName("leap")
class LeapAction : P3Action {
    override val colour get() = Colour.MAGENTA

    @Transient
    override val priority = 50

    override suspend fun execute(player: LocalPlayer) {
        // (the leap that's ready: Spirit Leap and Infinileap cool down separately)
        val leap = LeapManager.bestLeap()
        val swap = if (leap !=
            null
        ) SwapManager.swapById(leap.id) else SwapManager.swapById("INFINITE_SPIRIT_LEAP", "SPIRIT_LEAP")
        if (!swap.success && !swap.already) return
        if (!swap.already) quoi.module.impl.dungeon.autop3.AutoP3.wait(1)
        if (mc.player !== player || LeapItem.of(player.mainHandItem.skyblockId) == null) return
        AutoP3.trace("open-leap-menu")
        player.useItem()
    }

    override fun feedbackMessage() = "Open Spirit Leap menu"
}
