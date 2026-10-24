package quoi.utils.skyblock.player

import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ServerboundContainerClosePacket
import net.minecraft.world.item.ItemStack
import quoi.api.events.ChatEvent
import quoi.api.events.PacketEvent
import quoi.api.events.core.EventListener
import quoi.api.events.core.on
import quoi.QuoiMod.mc
import quoi.annotations.Init
import quoi.api.commands.QuoiCommand
import quoi.utils.ChatUtils.modMessage
import quoi.utils.StringUtils.noControlCodes
import quoi.utils.skyblock.item.ItemUtils.loreString
import quoi.utils.skyblock.player.container.menuSettings
import quoi.utils.skyblock.player.container.task.ContainerManager
import quoi.utils.skyblock.player.container.task.ContainerTaskResult
import quoi.utils.skyblock.player.container.task.menu
import quoi.utils.skyblock.player.container.task.containerTask

@Init
object LoadoutSwapper : EventListener {
    private val loadoutSlots = listOf(14, 15, 16, 23, 24, 25, 32, 33, 34, 41, 42, 43)
    private val loadoutMenu = Regex("""^\(\d+/\d+\) Loadouts$""")

    // quick swaps (boss routes) don't wait for Hypixel to reopen the menu: like Noamm's loadout hotkeys they close
    // straight away and silently close the reopened menu; the equip itself is confirmed by the "You equipped" message
    private var autoCloseUntil = 0L
    private var equipPendingUntil = 0L
    /** True from a quick swap's click until Hypixel confirms the equip (at most 1.5s). */
    val equipping get() = System.currentTimeMillis() < equipPendingUntil

    init {
        on<PacketEvent.Received, ClientboundOpenScreenPacket> {
            if (System.currentTimeMillis() > autoCloseUntil || !loadoutMenu.matches(packet.title.string.noControlCodes)) return@on
            cancel()
            mc.connection?.send(ServerboundContainerClosePacket(packet.containerId))
        }
        on<ChatEvent.Packet> {
            if (unformatted.startsWith("You equipped ")) equipPendingUntil = 0L
        }

        QuoiCommand.command.sub("loadout") { slot: Int ->
            if (!equip(slot)) modMessage("&cA container action is already in progress.")
        }.description("Equips a loadout slot from 1 to ${loadoutSlots.size}.")
    }

    @JvmOverloads
    fun equip(
        slot: Int,
        preventMove: Boolean = true,
        blockInput: Boolean = false,
        fastMode: Boolean = false,
        quick: Boolean = false,
    ): Boolean {
        if (slot !in 1..loadoutSlots.size) {
            modMessage("&cInvalid loadout slot. Use &e/quoi loadout <1-${loadoutSlots.size}>&c.")
            return false
        }
        if (ContainerManager.active) return false

        val targetSlot = loadoutSlots[slot - 1]
        val newTask = containerTask(
            name = "Loadout $slot",
            settings = menuSettings(preventMovement = preventMove, blockInput = blockInput, fastMode = fastMode),
        ) {
            openContainer("loadout", "(1/3) Loadouts")
            check("Loadout slot $slot is not equipable") {
                mc.player?.containerMenu?.items?.getOrNull(targetSlot)?.isLoadoutButton() == true
            }
            pickup(targetSlot.menu)
            closeContainer()
            if (!quick) awaitContainer("(1/3) Loadouts")

            onFinished { result ->
                when (result) {
                    ContainerTaskResult.Success -> {
                        if (quick) {
                            autoCloseUntil = System.currentTimeMillis() + 3000
                            equipPendingUntil = System.currentTimeMillis() + 1500
                        }
                        modMessage("&aEquipped loadout &f$slot")
                    }
                    ContainerTaskResult.Busy,
                    ContainerTaskResult.Cancelled -> Unit
                    is ContainerTaskResult.Failure -> modMessage("&c${result.message}.")
                }

            }
        }

        return newTask.run().result == null
    }

    private fun ItemStack.isLoadoutButton(): Boolean {
        val lore = loreString?.noControlCodes ?: return false
        return lore.contains("Left-click to equip!")
    }
}
