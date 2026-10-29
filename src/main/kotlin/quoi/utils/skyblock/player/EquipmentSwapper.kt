package quoi.utils.skyblock.player

import net.minecraft.world.item.ItemStack
import quoi.QuoiMod.mc
import quoi.annotations.Init
import quoi.api.commands.QuoiCommand
import quoi.api.commands.internal.GreedyString
import quoi.utils.ChatUtils.modMessage
import quoi.utils.StringUtils.noControlCodes
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.player.container.CONTAINER_MENU
import quoi.utils.skyblock.player.container.IContainerSettings
import quoi.utils.skyblock.player.container.task.ContainerManager
import quoi.utils.skyblock.player.container.task.ContainerTaskResult
import quoi.utils.skyblock.player.container.task.containerTask
import quoi.utils.skyblock.player.container.task.item

@Init
object EquipmentSwapper {

    init {
        QuoiCommand.command.sub("equip") { name: GreedyString ->
            if (!equip(name.string)) modMessage("&cAn equipment swap is already in progress.")
        }.description("Equips items from your inventory through /eq.")
    }

    fun equip(
        name: String,
        settings: IContainerSettings = CONTAINER_MENU,
        itemId: String? = null,
        timeout: Int = 20,
    ): Boolean {
        val player = mc.player ?: return false
        if ((name.isBlank() && itemId == null) || ContainerManager.active) return false

        val matches = { stack: ItemStack ->
            !stack.isEmpty && if (itemId != null) stack.skyblockId == itemId
            else stack.displayName.string.noControlCodes.contains(name, ignoreCase = true)
        }

        if ((36..39).any { matches(player.inventory.getItem(it)) }) return true

        val newTask = containerTask(name = "Equipment", settings = settings) {
            openContainer("stats", "Stats & Equipment", timeout = timeout)

            quickMove(item(matches).inv, timeout = timeout, failureMessage = "Could not find $name in your inventory.")
            catchContainer("Stats & Equipment")

            onFinished { result ->
                if (result is ContainerTaskResult.Failure) modMessage("&c${result.message}.")
            }
        }

        return newTask.run().result == null
    }
}
