package quoi.module.impl.dungeon.autop3.rings

import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket
import net.minecraft.world.InteractionHand
import quoi.QuoiMod.mc
import quoi.api.colour.Colour
import quoi.api.events.core.wait
import quoi.config.TypeName
import quoi.module.impl.dungeon.autop3.AutoP3
import quoi.module.impl.dungeon.autop3.P3Rotations
import quoi.utils.WorldUtils.startPrediction
import quoi.utils.center
import quoi.utils.equalsOneOf
import quoi.utils.getDirection
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.item.TeleportUtils.getEtherPos
import quoi.utils.skyblock.player.PlayerUtils.swingHand
import quoi.utils.skyblock.player.SwapManager

@TypeName("boom")
class BoomAction(val yaw: Float = 0f, val pitch: Float = 0f, val target: BlockPos? = null) : P3Action {
    override val colour get() = Colour.RED

    @Transient
    override val priority = 60

    override suspend fun execute(player: LocalPlayer) {
        val direction = target?.let { getDirection(player.eyePosition, it.center) }
        P3Rotations.turnTo(direction?.yaw ?: yaw, direction?.pitch ?: pitch)
        val eyePos = player.eyePosition
        val block = target ?: eyePos.getEtherPos(yaw, pitch, 6.0, wholeBlocks = false).pos ?: return
        if (eyePos.distanceToSqr(block.center) > 36.0) return

        if (!player.mainHandItem.skyblockId.equalsOneOf("INFINITE_SUPERBOOM_TNT", "SUPERBOOM_TNT")) {
            val swap = SwapManager.swapById("INFINITE_SUPERBOOM_TNT", "SUPERBOOM_TNT")
            if (!swap.success && !swap.already) return
            if (!swap.already) quoi.module.impl.dungeon.autop3.AutoP3.wait(1)
        }

        if (mc.player !== player ||
            !player.mainHandItem.skyblockId.equalsOneOf("INFINITE_SUPERBOOM_TNT", "SUPERBOOM_TNT")
        ) return
        AutoP3.trace("boom block=$block yaw=$yaw pitch=$pitch")
        mc.gameMode?.startPrediction { sequence ->
            ServerboundPlayerActionPacket(
                ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
                block,
                Direction.UP,
                sequence
            )
        }
        player.swingHand(attack = true)
    }

    override fun feedbackMessage() = "Boom ${yaw.toInt()} ${pitch.toInt()}!"
}
