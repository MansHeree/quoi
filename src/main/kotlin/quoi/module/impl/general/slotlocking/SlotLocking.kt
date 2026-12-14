package quoi.module.impl.general.slotlocking

import java.io.File
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.client.resources.sounds.SimpleSoundInstance
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.Identifier
import net.minecraft.sounds.SoundEvent
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.ChestMenu
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.inventory.InventoryMenu
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import quoi.QuoiMod.logger
import quoi.QuoiMod.mc
import quoi.api.events.AreaEvent
import quoi.api.events.ChatEvent
import quoi.api.events.GuiEvent
import quoi.api.events.PlayerEvent
import quoi.api.events.ServerEvent
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.api.input.Keybinds
import quoi.api.input.Keyboard
import quoi.api.input.Mouse
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.location.Island
import quoi.api.skyblock.location.Location
import quoi.config.configPath
import quoi.mixins.accessors.AbstractContainerScreenAccessor
import quoi.module.Module
import quoi.module.settings.impl.KeybindComponent
import quoi.module.settings.impl.Keybinding
import quoi.utils.ChatUtils
import quoi.utils.ChatUtils.modMessage
import quoi.utils.Scheduler
import quoi.utils.StringUtils.noControlCodes
import quoi.utils.render.DrawContextUtils.drawImage
import quoi.utils.render.DrawContextUtils.drawLine
import quoi.utils.render.DrawContextUtils.rect
import quoi.utils.skyblock.item.ItemUtils.extraAttributes
import quoi.utils.skyblock.item.ItemUtils.lore
import quoi.utils.skyblock.item.ItemUtils.skyblockId
import quoi.utils.skyblock.item.ItemUtils.skyblockUuid
import quoi.utils.skyblock.player.container.ContainerUtils.hoveredSlot

/**
 * Locks inventory slots and SkyBlock items, and binds hotbar slots to inventory slots.
 *
 * Ported from Firmament's slot locking (code GPL-3.0-or-later, lock icons CC-BY-4.0), by Linnea Gräf and the Firmament
 * contributors: https://github.com/nea89o/Firmament
 */
object SlotLocking : Module(
    "Slot Locking",
    area = null,
    desc = "Locks inventory slots and items so they can't be moved, dropped or sold by accident, and binds hotbar " +
        "slots to inventory slots for quick swaps. Ported from Firmament."
) {
    private val lockSlotKey by keybind(
        "Lock slot", Keybinds.KEY_L,
        desc = "Tap over a slot of your inventory to lock or unlock it: nothing can be moved out of, into or dropped " +
            "from a locked slot. On a bound slot it removes the binding instead."
    )
    private val lockItemKey by KeybindComponent(
        "Lock item", Keybinding(Keyboard.key(Keybinds.KEY_L), mutableSetOf(Keyboard.key(Keybinds.KEY_LEFT_SHIFT))),
        desc = "Over an item, locks it by its SkyBlock UUID: it can still be moved around, but not dropped, sold, " +
            "traded or salvaged. Press again to unlock it."
    )
    private val bindKey by keybind(
        "Bind slot", Keybinds.KEY_L,
        desc = "Hold over a hotbar slot and let go over another slot of your inventory (or the other way round) to " +
            "bind them; shift-clicking either then swaps them. Let go over a slot on the same side to remove its bindings."
    )
    private val lockBound by switch(
        "Lock bound slots",
        desc = "Stops bound slots from being moved, except by the bound-slot swap."
    )
    private val requireShift by switch(
        "Shift-click bound slots", true,
        desc = "Swap a bound pair only with shift-click. Off: a plain click swaps them too."
    )
    private val bindOnlyInInventory by switch(
        "Bind only in inventory",
        desc = "Only swap bound slots in your own inventory, not in chests and other menus."
    )
    private val multiBind by switch(
        "Allow multi binding", true,
        desc = "Lets one hotbar slot be bound to several inventory slots."
    )
    private val protectHuntingBox by switch(
        "Protect hunting box",
        desc = "Blocks dropping or selling any Hunting Box. It changes its UUID when you switch tools, so it can't be " +
            "locked as an item."
    )
    private val allowDungeonDrops by switch(
        "Allow dungeon abilities", true,
        desc = "Lets the drop key through on a locked hotbar slot in dungeons, where it uses your class ability."
    )
    private val protectMessage by switch("Protect message", true, desc = "Says in chat when an item was protected.")
    private val protectSound by switch("Protect sound", true, desc = "Plays a sound when an item was protected.")
    private val showBindings by selector(
        "Show bindings", "Only boxes", listOf("Always", "Only boxes", "Only when hovered"),
        desc = "Always: a box on each bound slot and a line between the pair. Only boxes: the line only while you " +
            "hover one of the pair. Only when hovered: nothing until you hover one."
    )

    private const val HIGHLIGHT = 0xFF00FF00.toInt()
    private const val BINDING = 0xC0A0F000.toInt()
    private val slotLockedIcon = Identifier.fromNamespaceAndPath("quoi", "ui/images/slot_locked.png")
    private val itemLockedIcon = Identifier.fromNamespaceAndPath("quoi", "ui/images/uuid_locked.png")

    private val storeFile get() = File(configPath, "slot_locking.json")
    private var loaded: SlotLockStore? = null
    private val store: SlotLockStore get() = loaded ?: readStore().also { loaded = it }

    // (locks are kept per SkyBlock profile, like Firmament's. Hypixel says which profile you're on when it's asked with
    // /profileid, and answers with two buttons under the ID, hidden here when it was this that asked)
    private val profileRegex = Regex("^Profile ID: ([a-z0-9-]+)$")
    private val profileIdButtons = setOf("CLICK THIS TO SUGGEST IT IN CHAT [DASHES]", "CLICK THIS TO SUGGEST IT IN CHAT [NO DASHES]")
    private var profileId: String? = null
    private var askedForProfileAt = 0L
    private val profile: ProfileData get() = store.profile(profileId ?: store.lastProfile ?: "default")
    private val inventory: DimensionData
        get() = if (Location.currentArea == Island.Rift) profile.rift else profile.overworld

    // (the slot the bind key went down over, until it comes back up)
    private var bindStart: Slot? = null

    init {
        on<ChatEvent.Packet> {
            if (unformatted in profileIdButtons && System.currentTimeMillis() - askedForProfileAt < 5_000) {
                cancel()
                return@on
            }
            val id = profileRegex.find(unformatted)?.groupValues?.get(1) ?: return@on
            profileId = id
            if (store.lastProfile == id) return@on
            store.lastProfile = id
            // (locks made before a profile ID was ever seen join the first profile seen, which may have locks already)
            store.profiles.remove("default")?.let { store.profile(id).absorb(it) }
            save()
        }
        // (Hypixel doesn't always say it on its own, so a few seconds after joining a SkyBlock server it's asked, as
        // Firmament does, unless the ID has come by then: Firmament, when it's installed, asks straight away)
        on<AreaEvent.Main> {
            if (profileId != null || area == null || area == Island.Unknown || area == Island.SinglePlayer) return@on
            Scheduler.scheduleTask(60) { askForProfile() }
        }
        // (asked again after a reconnect, which may be another account)
        on<ServerEvent.Disconnect> { profileId = null }

        // (lowest priority: a text box in the menu, the inventory search bar, takes its keys first)
        on<GuiEvent.Key.Press>(Priority.LOWEST) { if (onKey(screen, Keyboard.key(key), down = true)) cancel() }
        on<GuiEvent.Key.Release>(Priority.LOWEST) { if (onKey(screen, Keyboard.key(key), down = false)) cancel() }
        on<GuiEvent.Click>(Priority.LOWEST) { if (onKey(screen, Mouse.key(button), down = state)) cancel() }

        on<GuiEvent.Slot.Click>(Priority.HIGHEST) {
            if (shouldBlock(slot, actionType, Origin.InventoryMove)) {
                cancel()
                return@on
            }
            // (a number key swaps the slot with that hotbar slot, which has to be allowed as well)
            if (actionType == ContainerInput.SWAP && button in 0..8 &&
                shouldBlock(hotbarSlot(button), actionType, Origin.InventoryMove)
            ) cancel()
        }
        on<GuiEvent.Slot.ThrowCarried>(Priority.HIGHEST) {
            if (shouldBlock(null, ContainerInput.THROW, Origin.InventoryMove, stack)) cancel()
        }
        on<PlayerEvent.Drop>(Priority.HIGHEST) {
            if (shouldBlock(hotbarSlot(player.inventory.selectedSlot), ContainerInput.THROW, Origin.DropFromHotbar)) cancel()
        }

        on<GuiEvent.Slot.DrawPost> { drawSlot(screen, ctx, slot) }
        on<GuiEvent.Open> { bindStart = null }
        on<GuiEvent.Removed> { bindStart = null }
    }

    // (only on Hypixel itself, which knows the command, and at most every 10 seconds)
    private fun askForProfile() {
        if (!enabled || profileId != null || mc.player == null) return
        if (!Location.inSkyblock || !Location.onHypixel || Location.onP3Sim) return
        val now = System.currentTimeMillis()
        if (now - askedForProfileAt < 10_000) return
        askedForProfileAt = now
        ChatUtils.command("profileid")
    }

    // (it may have been off while you changed account or profile, so the ID is asked for again)
    override fun onEnable() {
        profileId = null
        super.onEnable()
    }

    // (your inventory menu's slot for a hotbar index: a real slot, so it gets the same checks as a clicked one)
    private fun hotbarSlot(index: Int): Slot? =
        player.inventoryMenu.slots.firstOrNull { it.container is Inventory && it.containerSlot == index }

    /**
     * For quoi's own selling (Auto Sell): whether the item at [index] of your inventory is locked against being sold.
     * Its clicks don't go through the menu, so they'd get past the checks below otherwise.
     */
    fun keepsFromSelling(index: Int, stack: ItemStack): Boolean {
        if (!enabled || stack.isEmpty) return false
        if (index in inventory.lockedSlots || (lockBound && inventory.bindingsOf(index).isNotEmpty())) return true
        if (protectHuntingBox && stack.isHuntingBox) return true
        return stack.skyblockUuid?.let { it in profile.lockedUuids } == true
    }

    // ---- keys ----

    // Firmament's keys: the bind key goes down over one slot and up over its partner; the lock key (the same key by
    // default) is a tap on one slot; the lock-item key works right away. Returns whether the key was used up.
    private fun onKey(screen: Screen, key: InputConstants.Key, down: Boolean): Boolean {
        if (screen !is AbstractContainerScreen<*>) return false
        val slot = screen.hoveredSlot
        if (down) {
            // (first: by default it's the lock key with Shift)
            if (lockItemKey.pressedBy(key)) return lockItem(slot)
            if (slot == null || slot.container !is Inventory) return false
            if (bindKey.pressedBy(key)) {
                if (bindStart == null) bindStart = slot
                return false
            }
            if (lockSlotKey.pressedBy(key)) toggleLock(slot)
            return false
        }

        val start = bindStart ?: return false
        val target = slot?.takeIf { it.container is Inventory }
        when {
            key == bindKey.key && target != null && target !== start && target.isHotbar != start.isHotbar -> {
                val (hotbar, other) = if (target.isHotbar) target to start else start to target
                inventory.bind(hotbar.containerSlot, other.containerSlot, multiBind)
                save()
                success()
            }
            key == lockSlotKey.key && target === start -> toggleLock(start)
            key == bindKey.key -> if (target != null && inventory.unbindAll(target.containerSlot)) save()
            else -> return false
        }
        bindStart = null
        return false
    }

    /** [key] is this bind's key, and its modifiers are held (either Shift, Ctrl or Alt counts). */
    private fun Keybinding.pressedBy(key: InputConstants.Key): Boolean =
        this.key != InputConstants.UNKNOWN && this.key == key && modifiers.all(::modifierDown)

    private fun modifierDown(key: InputConstants.Key) = when (key.takeIf { it.type == InputConstants.Type.KEYSYM }?.value) {
        Keybinds.KEY_LEFT_SHIFT, Keybinds.KEY_RIGHT_SHIFT -> Keyboard.Modifier.isShiftDown
        Keybinds.KEY_LEFT_CONTROL, Keybinds.KEY_RIGHT_CONTROL -> Keyboard.Modifier.isCtrlDown
        Keybinds.KEY_LEFT_ALT, Keybinds.KEY_RIGHT_ALT -> Keyboard.Modifier.isAltDown
        else -> Keyboard.isKeyDown(key)
    }

    private fun toggleLock(slot: Slot) {
        if (slot.container !is Inventory) return
        inventory.toggleLock(slot.containerSlot)
        save()
        success()
    }

    private fun lockItem(slot: Slot?): Boolean {
        val stack = slot?.item?.takeUnless { it.isEmpty } ?: return false
        if (stack.isHuntingBox) {
            modMessage(
                "&cThe Hunting Box changes its UUID when you switch tools, so it can't be locked as an item. " +
                    "&aTurn on Protect hunting box instead."
            )
            failure()
            return true
        }
        val uuid = stack.skyblockUuid ?: return false
        profile.toggleUuid(uuid)
        save()
        success()
        return true
    }

    // ---- protection (Firmament's IsSlotProtectedEvent) ----

    private enum class Origin { DropFromHotbar, Salvage, InventoryMove }

    // (protect beats protectSilent only if it comes first: whichever blocks first decides whether you're told)
    private class Verdict {
        var blocked = false
        var silent = false

        fun protect() {
            if (!blocked) silent = false
            blocked = true
        }

        fun protectSilent() {
            if (!blocked) silent = true
            blocked = true
        }
    }

    /**
     * Whether [slot] (or [stack], the item on the cursor) has to stay out of [action]. Says why, unless the block was
     * silent: the bound-slot swap, or the salvage button (whose items each say so themselves).
     */
    private fun shouldBlock(slot: Slot?, action: ContainerInput, origin: Origin, stack: ItemStack? = null): Boolean {
        val item = stack ?: slot?.item ?: return false
        val verdict = Verdict()
        protectSalvage(slot, verdict)
        protectItem(slot, item, action, verdict)
        // (before the slot lock: shift-clicking a bound slot is a silent swap even with Lock bound slots on)
        swapBound(slot, action, verdict)
        protectSlot(slot, verdict)
        // (in dungeons the drop key uses your class ability)
        if (verdict.blocked && origin == Origin.DropFromHotbar && allowDungeonDrops && Dungeon.inDungeons) return false
        if (verdict.blocked && !verdict.silent) tellProtected(item)
        return verdict.blocked
    }

    // The "Salvage Items" button is held back while anything waiting to be salvaged is protected.
    private fun protectSalvage(slot: Slot?, verdict: Verdict) {
        if (slot == null || !slot.hasItem() || slot.item.hoverName.string.noControlCodes != "Salvage Items") return
        var anyProtected = false
        for (i in 0 until slot.containerSlot) {
            if (shouldBlock(null, ContainerInput.THROW, Origin.Salvage, slot.container.getItem(i))) anyProtected = true
        }
        if (anyProtected) verdict.protectSilent()
    }

    private val keepsItem = setOf(
        ContainerInput.SWAP, ContainerInput.PICKUP, ContainerInput.QUICK_MOVE,
        ContainerInput.QUICK_CRAFT, ContainerInput.CLONE, ContainerInput.PICKUP_ALL,
    )

    // Items locked by UUID (and Hunting Boxes, if set) can be moved about, but not dropped, nor put into a shop, trade
    // or salvage menu.
    private fun protectItem(slot: Slot?, item: ItemStack, action: ContainerInput, verdict: Verdict) {
        val screen = mc.gui.screen() as? AbstractContainerScreen<*>
        val selling = isNpcShop(screen) || isTradeScreen(screen) || isSalvageScreen(screen)
        if ((!selling || slot?.container !is Inventory) && action in keepsItem) return
        if (item.isEmpty) return
        if (protectHuntingBox && item.isHuntingBox) return verdict.protect()
        val uuid = item.skyblockUuid ?: return
        if (uuid in profile.lockedUuids) verdict.protect()
    }

    // Shift-clicking a bound slot swaps it with its partner instead of moving it.
    private fun swapBound(slot: Slot?, action: ContainerInput, verdict: Verdict) {
        if (action != ContainerInput.QUICK_MOVE && !(action == ContainerInput.PICKUP && !requireShift)) return
        val menu = (mc.gui.screen() as? AbstractContainerScreen<*>)?.menu ?: return
        if (bindOnlyInInventory && menu !is InventoryMenu) return
        if (slot == null || slot.container !is Inventory) return
        val bindings = inventory.bindingsOf(slot.containerSlot)
        if (bindings.isEmpty()) return
        verdict.protectSilent()
        // (a hotbar slot bound to several slots doesn't know which one to swap with)
        val binding = bindings.singleOrNull() ?: return
        val partner = menu.slots.firstOrNull { it.container is Inventory && it.containerSlot == binding.inventory } ?: return
        gameMode.handleContainerInput(menu.containerId, partner.index, binding.hotbar, ContainerInput.SWAP, player)
    }

    // A locked slot (and with Lock bound slots, a bound one) takes part in nothing.
    private fun protectSlot(slot: Slot?, verdict: Verdict) {
        if (slot == null || slot.container !is Inventory) return
        val index = slot.containerSlot
        if (index in inventory.lockedSlots || (lockBound && inventory.bindingsOf(index).isNotEmpty())) verdict.protect()
    }

    private fun tellProtected(item: ItemStack) {
        if (protectMessage) modMessage(
            "&cProtected your &f${item.hoverName.string.noControlCodes}&c. To unlock it, use Slot Locking's Lock slot " +
                "or Lock item key over it" + (if (lockBound) " (or turn off Lock bound slots, if it's bound)" else "") + "."
        )
        if (protectSound) failure()
    }

    // (Firmament's sounds, played as UI sounds: an arrow hitting a player, and an anvil being placed, which 26.4 doesn't
    // have, so there it's the anvil landing)
    private val dingSound = Identifier.fromNamespaceAndPath("minecraft", "entity.arrow.hit_player")
    private val anvilSound by lazy {
        listOf("block.anvil.place", "block.anvil.land").map { Identifier.fromNamespaceAndPath("minecraft", it) }
            .first { BuiltInRegistries.SOUND_EVENT.containsKey(it) }
    }

    private fun success() = uiSound(dingSound)

    private fun failure() = uiSound(anvilSound)

    private fun uiSound(id: Identifier) {
        val sound = SoundEvent.createVariableRangeEvent(id)
        //? if >=26.4 {
        /*mc.soundManager.play(SimpleSoundInstance.forUI(net.minecraft.core.Holder.direct(sound)))
        *///?} else {
        mc.soundManager.play(SimpleSoundInstance.forUI(sound, 1f))
        //?}
    }

    private fun isSalvageScreen(screen: AbstractContainerScreen<*>?) =
        screen?.title?.string?.noControlCodes?.contains("Salvage Item") == true

    // (the item 5 from the end of a chest menu: "⇦ Your stuff" in a trade, "Sell Item" or a buyback in an NPC shop)
    private fun markerItem(screen: AbstractContainerScreen<*>?): ItemStack? {
        val container = (screen?.menu as? ChestMenu)?.container ?: return null
        if (container.containerSize < 9) return null
        return container.getItem(container.containerSize - 5).takeUnless { it.isEmpty }
    }

    private fun isTradeScreen(screen: AbstractContainerScreen<*>?) =
        markerItem(screen)?.hoverName?.string?.noControlCodes == "⇦ Your stuff"

    private fun isNpcShop(screen: AbstractContainerScreen<*>?): Boolean {
        val item = markerItem(screen) ?: return false
        return item.hoverName.string.noControlCodes == "Sell Item" ||
            item.lore?.lastOrNull()?.noControlCodes == "Click to buyback!"
    }

    private val ItemStack.isHuntingBox: Boolean
        get() = skyblockId == "HUNTING_TOOLKIT" || extraAttributes?.contains("tool_kit") == true

    // ---- drawing (container-relative coordinates, drawn over the slot's item) ----

    private fun drawSlot(screen: Screen, ctx: GuiGraphicsExtractor, slot: Slot) {
        if (screen !is AbstractContainerScreen<*>) return
        val inInventory = slot.container is Inventory
        val slotLocked = inInventory && slot.containerSlot in inventory.lockedSlots
        val itemLocked = profile.lockedUuids.isNotEmpty() && slot.item.skyblockUuid?.let { it in profile.lockedUuids } == true
        if (slotLocked || itemLocked) ctx.drawImage(if (slotLocked) slotLockedIcon else itemLockedIcon, slot.x, slot.y, 16, 16)
        if (!inInventory) return

        // (each pair is drawn with its hotbar slot, which comes after the rest of your inventory, so it's on top)
        if (slot.isHotbar) drawBindings(screen, ctx, slot)

        val start = bindStart ?: return
        val target = screen.hoveredSlot?.takeIf { it.container is Inventory && (it === start || it.isHotbar != start.isHotbar) }
        // (drawn with whichever of the two comes later, so the line is on top of both)
        val last = if (target != null && target.index > start.index) target else start
        if (slot === last) drawBindDrag(screen, ctx, start, target)
    }

    private fun drawBindings(screen: AbstractContainerScreen<*>, ctx: GuiGraphicsExtractor, hotbar: Slot) {
        val pairs = inventory.boundSlots.filter { it.hotbar == hotbar.containerSlot }
        if (pairs.isEmpty()) return
        val hovered = screen.hoveredSlot
        var hotbarHighlit = hovered === hotbar
        var anyDrawn = false
        for (pair in pairs) {
            val other = screen.menu.slots.firstOrNull { it.container is Inventory && it.containerSlot == pair.inventory } ?: continue
            val pairHovered = hovered === hotbar || hovered === other
            if (!pairHovered && showBindings.selected == "Only when hovered") continue
            anyDrawn = true
            if (pairHovered) hotbarHighlit = true
            val colour = if (pairHovered) HIGHLIGHT else BINDING
            if (pairHovered || showBindings.selected == "Always") {
                val (fromX, fromY) = hotbar.lineCentre
                val (toX, toY) = other.lineCentre
                ctx.drawLine(fromX, fromY, toX, toY, colour)
            }
            ctx.box(other.x, other.y, colour)
        }
        if (anyDrawn) ctx.box(hotbar.x, hotbar.y, if (hotbarHighlit) HIGHLIGHT else BINDING)
    }

    // While binding: the slot it started on, and a line from it to the slot under the cursor, or the cursor itself.
    private fun drawBindDrag(screen: AbstractContainerScreen<*>, ctx: GuiGraphicsExtractor, start: Slot, target: Slot?) {
        ctx.box(start.x, start.y, HIGHLIGHT)
        val (fromX, fromY) = start.lineCentre
        when {
            target == null -> {
                val origin = screen as AbstractContainerScreenAccessor
                val mouseX = mc.mouseHandler.getScaledXPos(mc.window) - origin.`quoi$getLeftPos`()
                val mouseY = mc.mouseHandler.getScaledYPos(mc.window) - origin.`quoi$getTopPos`()
                ctx.drawLine(fromX, fromY, mouseX.toFloat(), mouseY.toFloat(), HIGHLIGHT)
            }
            target !== start -> {
                val (toX, toY) = target.lineCentre
                ctx.drawLine(fromX, fromY, toX, toY, HIGHLIGHT)
                ctx.box(target.x, target.y, HIGHLIGHT)
            }
        }
    }

    // (a one-pixel outline around a slot, like Firmament's)
    private fun GuiGraphicsExtractor.box(x: Int, y: Int, colour: Int) {
        rect(x, y, 17, 1, colour)
        rect(x, y + 16, 17, 1, colour)
        rect(x, y, 1, 17, colour)
        rect(x + 16, y, 1, 17, colour)
    }

    private val Slot.isHotbar get() = containerSlot < 9

    // (a hotbar slot's line leaves from its top edge, any other slot's from its bottom edge)
    private val Slot.lineCentre: Pair<Float, Float>
        get() = (x + 9f) to (if (isHotbar) y.toFloat() else y + 16f)

    // ---- saving ----

    private fun readStore(): SlotLockStore {
        val file = storeFile
        if (!file.isFile) return SlotLockStore()
        return runCatching { SlotLockStore.fromJson(file.readText()) }.getOrNull() ?: run {
            logger.warn("[SlotLocking] couldn't read {}, starting empty (the old file is kept as {}.bak)", file, file.name)
            runCatching { file.copyTo(File(file.path + ".bak"), overwrite = true) }
            SlotLockStore()
        }
    }

    private fun save() {
        val file = storeFile
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(store.toJson())
        }.onFailure { logger.warn("[SlotLocking] couldn't save {}: {}", file, it.message) }
    }
}
