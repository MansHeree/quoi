package quoi.module.impl.dungeon.autop3

import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import net.minecraft.core.BlockPos
import net.minecraft.tags.ItemTags
import net.minecraft.world.InteractionHand
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.HitResult
import quoi.QuoiMod.mc
import quoi.api.events.core.asyncScope
import quoi.api.events.core.wait
import quoi.api.skyblock.dungeon.Dungeon
import quoi.config.ConfigSystem
import quoi.config.configPath
import quoi.utils.center
import quoi.utils.getDirection
import quoi.utils.skyblock.player.PlayerUtils
import quoi.utils.skyblock.player.PlayerUtils.swingHand
import quoi.utils.skyblock.player.SwapManager
import java.io.File

internal object P3Mining {
    private var blocks = emptyList<BlockPos>()
    private var job: Job? = null
    var active = false
        private set

    fun reload() {
        blocks = ConfigSystem.load(File(configPath, "dungeonbreaker_blocks.json")) { emptyList<BlockPos>() }
    }

    fun tick() {
        val player = mc.player ?: return
        val level = mc.level ?: return
        if (!AutoP3.normalMining || AutoP3.editMode || !AutoP3.enabled || !Dungeon.inBoss ||
            Dungeon.floor?.floorNumber != 7 || mc.gui.screen() != null
        ) {
            cancel()
            return
        }
        if (job?.isActive == true || P3Rotations.itemBusy || !player.onGround()) return
        val tool = PlayerUtils.breakerSlot ?: (0..8).firstOrNull {
            player.inventory.getItem(it).`is`(ItemTags.PICKAXES)
        } ?: return
        val eye = player.eyePosition
        val reach = player.blockInteractionRange()
        val target = blocks.asSequence().filter {
            level.isLoaded(it) && !level.getBlockState(it).isAir && it.distToCenterSqr(eye) <= reach * reach &&
                !Dungeon.isProtectedBlock(it)
        }.sortedBy { it.distToCenterSqr(eye) }.firstOrNull {
            val hit = level.clip(ClipContext(eye, it.center, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
            hit.type == HitResult.Type.BLOCK && hit.blockPos == it
        } ?: return
        job = AutoP3.asyncScope.launch {
            active = true
            var started = false
            try {
                val direction = getDirection(player.eyePosition, target.center)
                P3Rotations.withItemAim(direction.yaw, direction.pitch) {
                    val swap = SwapManager.swapToSlot(tool)
                    if (!swap.success) return@withItemAim
                    if (!swap.already) quoi.module.impl.dungeon.autop3.AutoP3.wait(1)
                    while (mc.player === player && mc.level === level && mc.gui.screen() == null &&
                        player.inventory.selectedSlot == tool && !level.getBlockState(target).isAir &&
                        target.distToCenterSqr(player.eyePosition) <= reach * reach
                    ) {
                        val hit = player.pick(reach, 1f, false) as? BlockHitResult
                        if (hit?.type != HitResult.Type.BLOCK || hit.blockPos != target) {
                            AutoP3.trace("mine-cancel crosshair-left-target=$target")
                            break
                        }
                        val gameMode = mc.gameMode ?: break
                        if (!started) {
                            AutoP3.trace("mine-start target=$target slot=$tool")
                            gameMode.startDestroyBlock(target, hit.direction)
                            started = true
                        } else gameMode.continueDestroyBlock(target, hit.direction)
                        player.swingHand(attack = true)
                        quoi.module.impl.dungeon.autop3.AutoP3.wait(1)
                    }
                    AutoP3.trace("mine-end target=$target air=${level.getBlockState(target).isAir}")
                }
            } finally {
                if (started) mc.gameMode?.stopDestroyBlock()
                active = false
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
        active = false
    }
}
