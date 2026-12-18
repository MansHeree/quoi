package quoi.utils.skyblock.player

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import net.minecraft.ChatFormatting
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import net.minecraft.network.chat.TextColor
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ServerboundContainerClickPacket
import net.minecraft.util.StringDecomposer
import net.minecraft.world.inventory.ContainerInput
import net.minecraft.world.item.ItemStack
import quoi.QuoiMod.logger
import quoi.annotations.Init
import quoi.annotations.Internal
import quoi.api.commands.QuoiCommand
import quoi.api.events.ChatEvent
import quoi.api.events.GameEvent
import quoi.api.events.PacketEvent
import quoi.api.events.PetEvent
import quoi.api.events.WorldEvent
import quoi.api.events.core.EventListener
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.api.skyblock.Pet
import quoi.api.skyblock.PetRarity
import quoi.api.skyblock.location.Location
import quoi.module.impl.render.clickgui.impl.Data
import quoi.utils.ChatUtils.modMessage
import quoi.utils.FormattingCodes
import quoi.utils.Shortcuts
import quoi.utils.skyblock.item.ItemUtils.extraAttributes
import quoi.utils.skyblock.item.ItemUtils.loreString

@Init
@OptIn(Internal::class)
object PetUtils : EventListener, Shortcuts {
    private val autopetPattern = PetMessages.autopet
    private val summonPattern = Regex("^You (summoned|despawned) your \\[Lvl (\\d+)] (.+?)(?: ✦)?!$")
    private val levelUpPattern = Regex("^Your (.+?) leveled up to level (\\d+)!$")
    private val petMenuPattern = Regex("""^(?:\(\d+/\d+\) )?Pets$""")
    private val petItemNamePattern = Regex("""^(?:⭐\s*)?\[Lvl\s+(\d+)]\s+(.+?)(?:\s+✦)?$""")

    // A loadout carries a pet ("Pet: [Lvl 100] Phoenix" in its lore), and equipping one swaps it with no pet message,
    // only "You equipped <loadout>!": the pet from before stayed tracked, so Auto Invincibility skipped its rod swap.
    private val loadoutMenuPattern = Regex("""^(?:\(\d+/\d+\) )?Loadouts$""")
    private val loadoutEquipPattern = Regex("^You equipped (.+)!$")
    private val loadoutLevelPattern = Regex("""^\[Lvl (\d+)]""")

    /** How long after a click in the loadouts menu a "You equipped" can still be its answer. */
    private const val LOADOUT_CLICK_MS = 5000L

    private val knownPets = mutableMapOf<String, Pet>()
    private val menuPets = mutableMapOf<Int, Pet>()
    private var trackedPet: Pet? = null
    private var clickedPet: Pet? = null
    private var petMenuContainerId: Int? = null

    /** A loadout as its menu item shows it; [pet] is null when it shows none. */
    private class Loadout(val name: String, val pet: Pet?)

    private var loadoutMenuContainerId: Int? = null
    private val menuLoadouts = mutableMapOf<Int, Loadout>()

    /** Every loadout seen in the menu, by lowercase name (loadouts belong to the profile, so these outlive a world change). */
    private val knownLoadouts = mutableMapOf<String, Loadout>()
    private var clickedLoadout: Loadout? = null
    private var loadoutClickedAt = 0L

    val currentPet: Pet?
        get() = trackedPet

    init {
        QuoiCommand.devCommand.sub("pet") {
            val pet = currentPet ?: return@sub modMessage("&cNo pet is currently tracked.")
            modMessage(
                listOf(
                    "&eTracked pet",
                    "&7Name: &f${pet.name}",
                    "&7Level: &f${pet.level ?: "unknown"}/${pet.maxLevel}",
                    "&7Rarity: &f${pet.rarity}",
                    "&7UUID: &f${pet.uuid ?: "unknown"}",
                    "&7Held item: &f${pet.heldItem ?: "none"}",
                    "&7Cached pets: &f${knownPets.size}",
                ).joinToString("\n"),
                prefix = "",
            )
        }.description("Shows the currently tracked pet data.")

        on<GameEvent.Load> {
            trackedPet = decodePet(Data.currentPet)
            persistPet(trackedPet)
        }

        on<ChatEvent.Packet> {
            if (!PetMessages.heard(unformatted, Location.inSkyblock, Location.onHypixel)) return@on

            loadoutEquipPattern.matchEntire(unformatted)?.groupValues?.get(1)?.let { loadout ->
                if (equippedLoadout(loadout)) return@on
            }

            summonPattern.matchEntire(unformatted)?.destructured?.let { (action, levelText, name) ->
                val pet = if (action == "summoned") {
                    val level = levelText.toIntOrNull()
                    val rarity = text.petRarity(name)
                    clickedPet
                        ?.takeIf { it.matches(name) }
                        ?.merge(Pet(Pet.cleanName(name), level = level, rarity = rarity))
                        ?: resolvePet(name, level, rarity)
                } else {
                    null
                }
                clickedPet = null
                changePet(pet, if (pet == null) PetEvent.Cause.DESPAWN else PetEvent.Cause.SUMMON)
                return@on
            }

            autopetPattern.matchEntire(unformatted)?.destructured?.let { (level, name) ->
                clickedPet = null
                changePet(resolvePet(name, level.toInt(), text.petRarity(name)), PetEvent.Cause.AUTOPET)
                return@on
            }

            levelUpPattern.matchEntire(unformatted)?.destructured?.let { (name, level) ->
                levelUpPet(name, level.toInt())
            }
        }

        on<PacketEvent.Received, ClientboundOpenScreenPacket>(Priority.HIGHEST) {
            menuPets.clear()
            clickedPet = null
            petMenuContainerId = packet.containerId.takeIf {
                Location.inSkyblock && petMenuPattern.matches(packet.title.string)
            }
            // (a click's loadout is kept: the menu reopens before its "You equipped" comes)
            menuLoadouts.clear()
            loadoutMenuContainerId = packet.containerId.takeIf {
                Location.inSkyblock && loadoutMenuPattern.matches(packet.title.string)
            }
        }

        on<PacketEvent.ReceivedPost, ClientboundContainerSetContentPacket> {
            // read from the packet: the menu may never be made on the client (opened silently)
            if (packet.containerId == loadoutMenuContainerId) packet.items.forEachIndexed(::cacheLoadout)
            if (packet.containerId != petMenuContainerId) return@on
            cachePetMenu(packet.containerId)
        }

        on<PacketEvent.ReceivedPost, ClientboundContainerSetSlotPacket> {
            if (packet.containerId == loadoutMenuContainerId) cacheLoadout(packet.slot, packet.item)
            if (packet.containerId != petMenuContainerId || !isPetSlot(packet.slot)) return@on
            cachePetSlot(packet.containerId, packet.slot)
        }

        on<PacketEvent.Sent, ServerboundContainerClickPacket>(Priority.HIGHEST) {
            val slot = packet.slotNum.toInt()
            // a left click equips a loadout; before its items have come any click may be one
            if (packet.containerId == loadoutMenuContainerId && packet.buttonNum.toInt() == 0 &&
                (slot in menuLoadouts || menuLoadouts.isEmpty())
            ) {
                clickedLoadout = menuLoadouts[slot]
                loadoutClickedAt = System.currentTimeMillis()
            }
            if (packet.containerId != petMenuContainerId ||
                packet.containerInput() != ContainerInput.PICKUP ||
                packet.buttonNum.toInt() != 0 ||
                !isPetSlot(slot)
            ) return@on

            clickedPet = menuPets[slot]
        }

        on<WorldEvent.Change> {
            knownPets.clear()
            menuPets.clear()
            clickedPet = null
            petMenuContainerId = null
            menuLoadouts.clear()
            loadoutMenuContainerId = null
            clickedLoadout = null
            loadoutClickedAt = 0L
        }
    }

    /**
     * "You equipped <name>!": the loadout's pet is out now (as its lore showed it), or, for a loadout clicked but not
     * read or one showing no pet, whichever pet is out isn't known. False if [name] isn't a loadout seen or just clicked.
     */
    private fun equippedLoadout(name: String): Boolean {
        val key = name.trim().lowercase()
        val clickedRecently = System.currentTimeMillis() - loadoutClickedAt <= LOADOUT_CLICK_MS
        val loadout = clickedLoadout?.takeIf { clickedRecently && it.name.lowercase() == key } ?: knownLoadouts[key]
        if (loadout == null && !clickedRecently) return false
        clickedLoadout = null
        loadoutClickedAt = 0L

        val pet = loadout?.pet
        logger.info(
            "[Pets] equipped loadout {}: pet {}",
            name.trim(),
            pet?.name ?: if (loadout == null) "unknown (its item wasn't read)" else "not shown, now unknown"
        )
        val current = trackedPet
        if (pet != null && current != null && current.matches(pet.name)) updatePet(current.merge(pet))
        else changePet(pet, PetEvent.Cause.LOADOUT)
        return true
    }

    private fun cacheLoadout(slot: Int, stack: ItemStack) {
        val loadout = stack.loadout()
        if (loadout == null) {
            menuLoadouts.remove(slot)
            return
        }
        menuLoadouts[slot] = loadout
        knownLoadouts[loadout.name.lowercase()] = loadout
    }

    /** The loadout a loadouts menu item equips, from its lore ("Pet: [Lvl 100] Ender Dragon"); null for any other item. */
    private fun ItemStack.loadout(): Loadout? {
        val lines = get(DataComponents.LORE)?.lines ?: return null
        val plain = lines.map { FormattingCodes.strip(it.string, ampersandCodes = false).trim() }
        if (plain.none { it.startsWith("Left-click to equip") }) return null
        val petLine = plain.indexOfFirst { it.startsWith("Pet:") }
        if (petLine < 0) return null
        val name = FormattingCodes.strip(hoverName.string, ampersandCodes = false).trim()
        if (name.isEmpty()) return null

        val shown = plain[petLine].removePrefix("Pet:").trim()
        val pet = if (shown.isEmpty() || shown.equals("None", ignoreCase = true)) null else resolvePet(
            shown,
            loadoutLevelPattern.find(shown)?.groupValues?.get(1)?.toIntOrNull(),
            lines[petLine].petRarity(shown),
        )
        return Loadout(name, pet)
    }

    val ItemStack.pet: Pet?
        get() {
            val attributes = extraAttributes ?: return null
            val rawPetInfo = attributes.getString("petInfo").orElse(null) ?: return null
            val petInfo = runCatching { Json.parseToJsonElement(rawPetInfo).jsonObject }.getOrNull() ?: return null
            val displayMatch = petItemNamePattern.matchEntire(hoverName.string.trim())
            val petType = petInfo.string("type")
            val name = displayMatch?.groupValues?.get(2)?.trim()
                ?: petType?.replace('_', ' ')
                    ?.lowercase()
                    ?.split(' ')
                    ?.joinToString(" ") { word -> word.replaceFirstChar(Char::titlecase) }
                ?: return null

            return Pet(
                name = name,
                level = displayMatch?.groupValues?.get(1)?.toIntOrNull(),
                rarity = PetRarity.fromName(petInfo.string("tier")),
                uuid = attributes.getString("uuid").orElse(null) ?: petInfo.string("uuid"),
                heldItem = petInfo.string("heldItem")?.takeUnless { it.isBlank() || it == "null" || it == "NONE" },
            )
        }

    private fun cachePetMenu(containerId: Int) {
        val menu = player.containerMenu.takeIf { it.containerId == containerId } ?: return
        menuPets.clear()
        var equippedPet: Pet? = null
        menu.slots.forEachIndexed { index, slot ->
            if (!isPetSlot(index)) return@forEachIndexed
            val stack = slot.item
            val pet = cacheMenuPet(index, stack) ?: return@forEachIndexed
            if (stack.loreString?.contains("Click to despawn!") == true) equippedPet = pet
        }

        equippedPet?.let(::reconcileMenuPet)
    }

    private fun cachePetSlot(containerId: Int, slot: Int) {
        val menu = player.containerMenu.takeIf { it.containerId == containerId } ?: return
        val stack = menu.slots.getOrNull(slot)?.item ?: return
        val pet = cacheMenuPet(slot, stack) ?: return
        if (stack.loreString?.contains("Click to despawn!") == true) reconcileMenuPet(pet)
    }

    private fun cacheMenuPet(slot: Int, stack: ItemStack): Pet? {
        val pet = stack.pet
        if (pet == null) {
            menuPets.remove(slot)
            return null
        }

        menuPets[slot] = pet
        cachePet(pet)
        return pet
    }

    private fun reconcileMenuPet(equipped: Pet) {
        if (equipped.uuid == null) return
        if (clickedPet?.uuid == equipped.uuid) return

        val current = trackedPet
        when {
            current == null -> changePet(equipped, PetEvent.Cause.MENU)
            current.uuid == null && current.matches(equipped.name) -> updatePet(current.merge(equipped))
            current.uuid != equipped.uuid -> changePet(equipped, PetEvent.Cause.MENU)
            else -> updatePet(current.merge(equipped))
        }
    }

    private fun isPetSlot(slot: Int): Boolean = slot in 10..43 && slot % 9 in 1..7

    private fun resolvePet(name: String, level: Int? = null, rarity: PetRarity = PetRarity.UNKNOWN,): Pet {
        val base = knownPets.values.singleOrNull { it.matches(name, rarity) }

        return Pet(
            name = base?.name ?: Pet.cleanName(name),
            level = level ?: base?.level,
            rarity = rarity.takeUnless { it == PetRarity.UNKNOWN } ?: base?.rarity ?: PetRarity.UNKNOWN,
            uuid = base?.uuid,
            heldItem = base?.heldItem,
        )
    }

    private fun changePet(pet: Pet?, cause: PetEvent.Cause) {
        trackedPet = pet
        pet?.let(::cachePet)
        persistPet(pet)
        PetEvent.Change(pet, cause).post()
    }

    private fun updatePet(pet: Pet) {
        if (trackedPet == pet) return

        trackedPet = pet
        cachePet(pet)
        persistPet(pet)
    }

    private fun levelUpPet(name: String, level: Int) {
        val current = trackedPet?.takeIf { it.matches(name) } ?: return
        if (current.level == level) return

        val pet = current.copy(level = level)
        updatePet(pet)
    }

    private fun cachePet(pet: Pet) {
        val uuid = pet.uuid ?: return
        knownPets[uuid] = knownPets[uuid]?.merge(pet) ?: pet
    }

    private fun Pet.merge(other: Pet): Pet = Pet(
        name = other.name,
        level = other.level ?: level,
        rarity = other.rarity.takeUnless { it == PetRarity.UNKNOWN } ?: rarity,
        uuid = other.uuid ?: uuid,
        heldItem = other.heldItem ?: heldItem,
    )

    private fun Component.petRarity(name: String): PetRarity {
        val nameStart = StringDecomposer.getPlainText(this).indexOf(Pet.cleanName(name), ignoreCase = true)
        if (nameStart < 0) return PetRarity.UNKNOWN

        var position = 0
        var matchedRarity = PetRarity.UNKNOWN

        StringDecomposer.iterateFormatted(this, Style.EMPTY) { _, style, codePoint ->
            if (position == nameStart) {
                matchedRarity = style.petRarity
                false
            } else {
                position += Character.charCount(codePoint)
                true
            }
        }

        return matchedRarity
    }

    private val Style.petRarity: PetRarity
        get() = when (color?.value) {
            TextColor.fromLegacyFormat(ChatFormatting.WHITE)?.getValue() -> PetRarity.COMMON
            TextColor.fromLegacyFormat(ChatFormatting.GREEN)?.getValue() -> PetRarity.UNCOMMON
            TextColor.fromLegacyFormat(ChatFormatting.BLUE)?.getValue() -> PetRarity.RARE
            TextColor.fromLegacyFormat(ChatFormatting.DARK_PURPLE)?.getValue() -> PetRarity.EPIC
            TextColor.fromLegacyFormat(ChatFormatting.GOLD)?.getValue() -> PetRarity.LEGENDARY
            TextColor.fromLegacyFormat(ChatFormatting.LIGHT_PURPLE)?.getValue() -> PetRarity.MYTHIC
            TextColor.fromLegacyFormat(ChatFormatting.RED)?.getValue() -> PetRarity.SPECIAL
            else -> PetRarity.UNKNOWN
        }

    private fun persistPet(pet: Pet?) {
        Data.currentPet = pet?.let(::encodePet).orEmpty()
    }

    private fun encodePet(pet: Pet): String = buildJsonObject {
        put("name", pet.name)
        pet.level?.let { put("level", it) }
        put("rarity", pet.rarity.name)
        pet.uuid?.let { put("uuid", it) }
        pet.heldItem?.let { put("heldItem", it) }
    }.toString()

    private fun decodePet(value: String): Pet? {
        if (value.isBlank()) return null
        if (!value.trimStart().startsWith('{')) return Pet(Pet.cleanName(value))

        return runCatching {
            val json = Json.parseToJsonElement(value).jsonObject
            val name = json.string("name")?.takeIf(String::isNotBlank) ?: return@runCatching null
            Pet(
                name = Pet.cleanName(name),
                level = json["level"]?.jsonPrimitive?.intOrNull,
                rarity = PetRarity.fromName(json.string("rarity")),
                uuid = json.string("uuid"),
                heldItem = json.string("heldItem"),
            )
        }.getOrNull()
    }

    private fun kotlinx.serialization.json.JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull
}
