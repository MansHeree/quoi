package quoi.module.impl.general.slotlocking

import kotlin.test.*

class SlotLockDataTest {
    @Test fun lockKeyLocksThenUnlocks() {
        val inv = DimensionData()
        assertEquals(LockChange.Locked, inv.toggleLock(12))
        assertTrue(12 in inv.lockedSlots)
        assertEquals(LockChange.Unlocked, inv.toggleLock(12))
        assertTrue(inv.lockedSlots.isEmpty())
    }

    @Test fun lockKeyOnABoundSlotOnlyUnbindsIt() {
        val inv = DimensionData()
        inv.bind(hotbar = 2, inventory = 20, multiBind = true)
        assertEquals(LockChange.Unbound, inv.toggleLock(20))
        assertTrue(inv.boundSlots.isEmpty())
        assertTrue(inv.lockedSlots.isEmpty())
        // (pressed again it's an ordinary slot)
        assertEquals(LockChange.Locked, inv.toggleLock(20))
    }

    @Test fun bindingUnlocksBothSlots() {
        val inv = DimensionData()
        inv.toggleLock(3)
        inv.toggleLock(30)
        inv.bind(hotbar = 3, inventory = 30, multiBind = true)
        assertTrue(inv.lockedSlots.isEmpty())
        assertEquals(setOf(BoundSlot(3, 30)), inv.boundSlots)
    }

    @Test fun anInventorySlotIsBoundToOneHotbarSlot() {
        val inv = DimensionData()
        inv.bind(hotbar = 1, inventory = 15, multiBind = true)
        inv.bind(hotbar = 4, inventory = 15, multiBind = true)
        assertEquals(setOf(BoundSlot(4, 15)), inv.boundSlots)
    }

    @Test fun multiBindLetsAHotbarSlotHaveSeveralPartners() {
        val inv = DimensionData()
        inv.bind(hotbar = 0, inventory = 9, multiBind = true)
        inv.bind(hotbar = 0, inventory = 10, multiBind = true)
        assertEquals(2, inv.bindingsOf(0).size)
        assertEquals(listOf(BoundSlot(0, 10)), inv.bindingsOf(10))
    }

    @Test fun withoutMultiBindAHotbarSlotKeepsOnlyItsLatestPartner() {
        val inv = DimensionData()
        inv.bind(hotbar = 0, inventory = 9, multiBind = false)
        inv.bind(hotbar = 0, inventory = 10, multiBind = false)
        assertEquals(setOf(BoundSlot(0, 10)), inv.boundSlots)
    }

    @Test fun unbindAllSaysWhetherThereWasABinding() {
        val inv = DimensionData()
        assertFalse(inv.unbindAll(5))
        inv.bind(hotbar = 5, inventory = 25, multiBind = true)
        assertTrue(inv.unbindAll(5))
        assertTrue(inv.boundSlots.isEmpty())
    }

    @Test fun itemLocksToggle() {
        val profile = ProfileData()
        assertTrue(profile.toggleUuid("abc"))
        assertTrue("abc" in profile.lockedUuids)
        assertFalse(profile.toggleUuid("abc"))
        assertTrue(profile.lockedUuids.isEmpty())
    }

    @Test fun storeRoundTrips() {
        val store = SlotLockStore(lastProfile = "p1")
        store.profile("p1").apply {
            lockedUuids += "uuid-1"
            overworld.toggleLock(7)
            overworld.bind(hotbar = 1, inventory = 22, multiBind = true)
            rift.toggleLock(30)
        }
        val back = SlotLockStore.fromJson(store.toJson())!!
        assertEquals("p1", back.lastProfile)
        val profile = back.profiles.getValue("p1")
        assertEquals(setOf("uuid-1"), profile.lockedUuids)
        assertEquals(setOf(7), profile.overworld.lockedSlots)
        assertEquals(setOf(BoundSlot(1, 22)), profile.overworld.boundSlots)
        assertEquals(setOf(30), profile.rift.lockedSlots)
        // (read back as mutable sets, so it can be changed again)
        profile.overworld.toggleLock(8)
        assertTrue(8 in profile.overworld.lockedSlots)
    }

    @Test fun aBrokenFileLosesOnlyTheBrokenBits() {
        val json = """
            {"profiles": {
                "p1": {"lockedUuids": ["u", null], "overworld": {"lockedSlots": [3, null, 99, -1],
                       "boundSlots": [{"hotbar": 2, "inventory": 20}, {"hotbar": 12, "inventory": 20}, null, {"hotbar": 1}]}},
                "p2": null,
                "p3": {}
            }}
        """.trimIndent()
        val store = SlotLockStore.fromJson(json)!!
        assertNull(store.lastProfile)
        val p1 = store.profiles.getValue("p1")
        assertEquals(setOf("u"), p1.lockedUuids)
        assertEquals(setOf(3), p1.overworld.lockedSlots)
        assertEquals(setOf(BoundSlot(2, 20)), p1.overworld.boundSlots)
        assertTrue(p1.rift.lockedSlots.isEmpty())
        assertFalse("p2" in store.profiles)
        assertTrue(store.profiles.getValue("p3").lockedUuids.isEmpty())
    }

    @Test fun notAStoreIsNull() {
        assertNull(SlotLockStore.fromJson("not json {"))
    }

    @Test fun absorbingKeepsTheseOnAClash() {
        val here = DimensionData().apply {
            bind(hotbar = 0, inventory = 9, multiBind = true)
            toggleLock(20)
        }
        val other = DimensionData().apply {
            bind(hotbar = 0, inventory = 10, multiBind = true) // hotbar 0 is bound here
            bind(hotbar = 1, inventory = 11, multiBind = true)
            bind(hotbar = 2, inventory = 20, multiBind = true) // 20 is locked here
            toggleLock(25)
            toggleLock(9) // 9 is bound here
        }
        here.absorb(other)
        assertEquals(setOf(BoundSlot(0, 9), BoundSlot(1, 11)), here.boundSlots)
        assertEquals(setOf(20, 25), here.lockedSlots)
    }

    @Test fun absorbingKeepsTheOtherSidesMultiBindings() {
        val here = DimensionData()
        val other = DimensionData().apply {
            bind(hotbar = 0, inventory = 9, multiBind = true)
            bind(hotbar = 0, inventory = 10, multiBind = true)
        }
        here.absorb(other)
        assertEquals(setOf(BoundSlot(0, 9), BoundSlot(0, 10)), here.boundSlots)
    }

    @Test fun profilesAbsorbItemLocksAndBothInventories() {
        val here = ProfileData(lockedUuids = linkedSetOf("a"))
        val other = ProfileData(lockedUuids = linkedSetOf("b")).apply {
            overworld.toggleLock(12)
            rift.toggleLock(13)
        }
        here.absorb(other)
        assertEquals(setOf("a", "b"), here.lockedUuids)
        assertEquals(setOf(12), here.overworld.lockedSlots)
        assertEquals(setOf(13), here.rift.lockedSlots)
    }

    @Test fun anImportWithoutACurrentProfileReads() {
        // (shaped like a file converted from Firmament's: no current profile yet, no item locks)
        val json = """
            {"profiles": {"p": {"lockedUuids": [],
                "overworld": {"lockedSlots": [5], "boundSlots": [{"hotbar": 0, "inventory": 18}]},
                "rift": {"lockedSlots": [], "boundSlots": []}}},
             "lastProfile": null}
        """.trimIndent()
        val store = SlotLockStore.fromJson(json)!!
        assertNull(store.lastProfile)
        val p = store.profiles.getValue("p")
        assertEquals(setOf(5), p.overworld.lockedSlots)
        assertEquals(setOf(BoundSlot(0, 18)), p.overworld.boundSlots)
        assertTrue(p.lockedUuids.isEmpty())
    }
}
