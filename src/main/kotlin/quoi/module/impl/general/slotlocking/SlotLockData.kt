package quoi.module.impl.general.slotlocking

import com.google.gson.GsonBuilder

/*
 * Ported from Firmament's slot locking (GPL-3.0-or-later), by Linnea Gräf and the Firmament contributors:
 * https://github.com/nea89o/Firmament
 *
 * Slot numbers here are player-inventory indices: hotbar 0-8, the rest of the inventory 9-35, armour 36-39, offhand 40.
 */

/** A hotbar slot bound to another slot of your inventory, so shift-clicking either one swaps the two. */
data class BoundSlot(val hotbar: Int, val inventory: Int)

/** What is locked and bound in one inventory. The Rift keeps an inventory of its own. */
class DimensionData(
    val lockedSlots: MutableSet<Int> = linkedSetOf(),
    val boundSlots: MutableSet<BoundSlot> = linkedSetOf(),
) {
    fun bindingsOf(index: Int): List<BoundSlot> = boundSlots.filter { it.hotbar == index || it.inventory == index }

    /** Drops every binding [index] is part of; true if there was one. */
    fun unbindAll(index: Int): Boolean = boundSlots.removeIf { it.hotbar == index || it.inventory == index }

    /**
     * Binds [hotbar] to [inventory] and unlocks both. An inventory slot is bound to one hotbar slot at most; without
     * [multiBind] a hotbar slot is bound to one inventory slot at most too.
     */
    fun bind(hotbar: Int, inventory: Int, multiBind: Boolean) {
        lockedSlots.remove(hotbar)
        lockedSlots.remove(inventory)
        boundSlots.removeIf { it.inventory == inventory }
        if (!multiBind) {
            unbindAll(hotbar)
            unbindAll(inventory)
        }
        boundSlots.add(BoundSlot(hotbar, inventory))
    }

    /** The lock key on a slot: a bound slot only loses its bindings; any other slot is locked, or unlocked. */
    fun toggleLock(index: Int): LockChange = when {
        unbindAll(index) -> LockChange.Unbound
        lockedSlots.remove(index) -> LockChange.Unlocked
        else -> {
            lockedSlots.add(index)
            LockChange.Locked
        }
    }

    /** Adds [other]'s locks and bindings, except where they clash with these (on a slot either side uses, these win). */
    fun absorb(other: DimensionData) {
        val boundHere = boundSlots.flatMapTo(hashSetOf()) { listOf(it.hotbar, it.inventory) }
        val lockedHere = lockedSlots.toSet()
        for (binding in other.boundSlots) {
            val slots = listOf(binding.hotbar, binding.inventory)
            if (slots.none { it in boundHere || it in lockedHere }) boundSlots.add(binding)
        }
        for (slot in other.lockedSlots) if (bindingsOf(slot).isEmpty()) lockedSlots.add(slot)
    }
}

enum class LockChange { Locked, Unlocked, Unbound }

/** Everything locked on one SkyBlock profile: items by their SkyBlock UUID, and slots in each inventory. */
class ProfileData(
    val lockedUuids: MutableSet<String> = linkedSetOf(),
    val overworld: DimensionData = DimensionData(),
    val rift: DimensionData = DimensionData(),
) {
    /** Locks [uuid], or unlocks it if it was locked; true when it's locked now. */
    fun toggleUuid(uuid: String): Boolean = if (lockedUuids.remove(uuid)) false else lockedUuids.add(uuid)

    /** Adds [other]'s locks and bindings (see [DimensionData.absorb]). */
    fun absorb(other: ProfileData) {
        lockedUuids.addAll(other.lockedUuids)
        overworld.absorb(other.overworld)
        rift.absorb(other.rift)
    }
}

/** The saved file: what is locked on each SkyBlock profile (by profile ID), and the last profile seen. */
class SlotLockStore(
    val profiles: MutableMap<String, ProfileData> = linkedMapOf(),
    var lastProfile: String? = null,
) {
    fun profile(id: String): ProfileData = profiles.getOrPut(id) { ProfileData() }

    fun toJson(): String = gson.toJson(this)

    companion object {
        private val gson = GsonBuilder().setPrettyPrinting().create()

        /**
         * Reads a saved store; null if [json] isn't one. Read through nullable mirrors of the classes, so a file edited
         * by hand (a missing part, a null, a slot that doesn't exist) loses only the broken bits.
         */
        fun fromJson(json: String): SlotLockStore? {
            val file = runCatching { gson.fromJson(json, StoreFile::class.java) }.getOrNull() ?: return null
            val store = SlotLockStore(lastProfile = file.lastProfile)
            file.profiles?.forEach { (id, profile) ->
                if (profile != null) store.profiles[id] = profile.toProfile()
            }
            return store
        }

        private class StoreFile(val profiles: Map<String, ProfileFile?>? = null, val lastProfile: String? = null)

        private class ProfileFile(
            val lockedUuids: List<String?>? = null,
            val overworld: DimensionFile? = null,
            val rift: DimensionFile? = null,
        ) {
            fun toProfile() = ProfileData(
                lockedUuids.orEmpty().filterNotNullTo(linkedSetOf()),
                overworld?.toDimension() ?: DimensionData(),
                rift?.toDimension() ?: DimensionData(),
            )
        }

        private class DimensionFile(val lockedSlots: List<Int?>? = null, val boundSlots: List<BoundFile?>? = null) {
            fun toDimension() = DimensionData(
                lockedSlots.orEmpty().filterNotNull().filterTo(linkedSetOf()) { it in 0..40 },
                boundSlots.orEmpty().mapNotNullTo(linkedSetOf()) { it?.toBound() },
            )
        }

        private class BoundFile(val hotbar: Int? = null, val inventory: Int? = null) {
            fun toBound(): BoundSlot? {
                val hotbar = hotbar?.takeIf { it in 0..8 } ?: return null
                val inventory = inventory?.takeIf { it in 9..40 } ?: return null
                return BoundSlot(hotbar, inventory)
            }
        }
    }
}
