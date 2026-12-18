package quoi.module.impl.dungeon.brroles

import quoi.api.skyblock.dungeon.enums.DungeonClass
import kotlin.test.*

class RoleClaimsTest {
    private fun claims(killing: Int = 2, role: Int? = 2, me: String = "Player1") = RoleClaims().apply {
        settingKilling = killing
        settingRole = role
        this.me = me
    }

    @Test fun theSettingsWithoutPartyChat() {
        val c = claims()
        assertEquals(2, c.count)
        assertEquals(2, c.mine)
        assertTrue(c.active)
        assertFalse(c.youOnDoor)
        assertEquals("role 2 of 2 (settings)", c.describe())
    }

    @Test fun allBoxesOrARolePastTheTeamSizeTurnsRolesOff() {
        assertEquals(0, claims(role = null).count)
        assertFalse(claims(role = null).active)
        assertEquals(0, claims(killing = 2, role = 3).count)
        assertEquals("roles off", claims(role = null).describe())
    }

    @Test fun theDoorSetting() {
        val c = claims(role = 0)
        assertTrue(c.youOnDoor)
        assertNull(c.mine)
        assertTrue(c.active)
        assertEquals("Player1", c.doorRunner)
    }

    @Test fun claimsInPartyChat() {
        val c = claims()
        assertEquals(
            RoleClaims.Claim.Role("Player1", you = true, role = 1, count = 3, clash = emptyList()),
            c.onChat("Party > [MVP+] Player1: !3br 1")
        )
        assertEquals(3, c.count)
        assertEquals(1, c.mine)
        assertEquals(
            RoleClaims.Claim.Role("SpyLume", you = false, role = 2, count = 3, clash = emptyList()),
            c.onChat("Party > SpyLume: !br 2")
        )
        assertEquals("SpyLume", c.holder(2))
        val clash = assertIs<RoleClaims.Claim.Role>(c.onChat("Party > [VIP] Nashes: !br 2"))
        assertEquals(listOf("SpyLume"), clash.clash)
        assertEquals("role 1 of 3 (party chat)", c.describe())
    }

    @Test fun aNewTeamSizeIsANewSync() {
        val c = claims()
        c.onChat("Party > SpyLume: !3br 2")
        c.onChat("Party > [MVP++] LeGekko: !2br 1")
        assertEquals(2, c.count)
        assertNull(c.holder(2))
        assertEquals("LeGekko", c.holder(1))
    }

    @Test fun theDoorInPartyChat() {
        val c = claims()
        c.onChat("Party > [MVP++] LeGekko: !3br 2")
        assertEquals(RoleClaims.Claim.Door("LeGekko", you = false), c.onChat("Party > [MVP++] LeGekko: !br d"))
        assertEquals("LeGekko", c.doorRunner)
        assertNull(c.holder(2))
        assertTrue(c.doorClaimed)
        assertFalse(c.youOnDoor)

        c.onChat("Party > [MVP+] Player1: !br d")
        assertTrue(c.youOnDoor)
        assertNull(c.mine)
        // (a role claimed after the door takes them off it)
        c.onChat("Party > [MVP+] Player1: !br 1")
        assertFalse(c.youOnDoor)
        assertEquals(1, c.mine)
    }

    @Test fun notClaims() {
        val c = claims()
        assertNull(c.onChat("Party > Player1: hello"))
        assertNull(c.onChat("Player1: !3br 2"))
        assertNull(c.onChat("Party > Player1: !5br 2"))
        assertNull(c.onChat("Party > Player1: !3br 5"))
        // (a role past the team size: the team size counts, the role doesn't)
        assertNull(c.onChat("Party > Player1: !2br 3"))
        assertEquals(2, c.count)
        assertEquals(2, c.mine)
    }

    @Test fun aNewRunIsBackOnTheSettings() {
        val c = claims()
        c.onChat("Party > [MVP+] Player1: !4br 3")
        c.newRun()
        assertEquals(2, c.count)
        assertEquals(2, c.mine)
        assertFalse(c.fromChat)
    }

    @Test fun masterModeGoesByClass() {
        val c = claims(killing = 4, role = 1).apply {
            master = true
            classRole =
                RoleClaims.masterRole(DungeonClass.Mage)
        }
        assertEquals(2, c.mine)
        assertEquals("role 2 of 4 (class, M7 roles)", c.describe())
        c.classRole = RoleClaims.masterRole(DungeonClass.Healer)
        assertTrue(c.youOnDoor)
        // (before the tab list says your class: the setting)
        c.classRole = null
        assertEquals(1, c.mine)
        // (All boxes stays off)
        assertEquals(
            0,
            claims(role = null).apply {
                master = true
                classRole = 2
            }.count
        )
        assertEquals(
            listOf(1, 2, 3, 4, 0, null),
            listOf(
                DungeonClass.Archer,
                DungeonClass.Mage,
                DungeonClass.Berserk,
                DungeonClass.Tank,
                DungeonClass.Healer,
                DungeonClass.Unknown
            ).map {
                RoleClaims.masterRole(it)
            }
        )
    }

    @Test fun doorKillsAndDropBottomAfterFairy() {
        val bottom = claims(killing = 4, role = 4).apply {
            doorKills = DoorKills.AfterFairy
            dropBottom = true
        }
        assertEquals(4, bottom.playing(late = false))
        assertEquals(4, bottom.planCount(late = false))
        assertTrue(bottom.youDropped(late = true))
        assertNull(bottom.playing(late = true))
        // (quad up to fairy, then trio with the door killing)
        assertEquals(4, bottom.planCount(late = true))

        val second = claims(killing = 4, role = 2).apply {
            doorKills = DoorKills.AfterFairy
            dropBottom = true
        }
        assertEquals(2, second.playing(late = true))
        assertFalse(second.youDropped(late = true))

        val door = claims(killing = 2, role = 0).apply { doorKills = DoorKills.Always }
        assertEquals(3, door.planCount(late = false))
        assertEquals(3, door.playing(late = false))
        assertEquals("door (kills, role 3), 2 killing (settings)", door.describe())
        assertNull(claims(role = 0).playing(late = false))
    }
}
