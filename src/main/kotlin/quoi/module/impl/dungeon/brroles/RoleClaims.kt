package quoi.module.impl.dungeon.brroles

import quoi.api.skyblock.dungeon.enums.DungeonClass

/** When the door runner kills too, by the site's Doorer kills plans: never, always, or only in rooms past fairy. */
enum class DoorKills { Never, Always, AfterFairy }

/**
 * Who kills what on blood rush: how many kill (2-4, the door runner besides) and your role.
 *
 * Each player sets both in the settings, for a team that runs together. Party chat overrides them for a run, for pickup
 * groups: "!3br 2" is "3 of us are killing, I am role 2", "!br 2" the same at the team size already set, "!br d" (or
 * "!3br d") is "I am on the door". A claim lasts until the dungeon ends. In master mode your class picks your role (the
 * site's M7 roles: 1 Archer, 2 Mage, 3 Berserk, 4 Tank, the Healer on the door) unless your setting is All boxes.
 *
 * With Door Kills the door runner kills too, as the last role; After Fairy only in rooms the rush reaches after fairy
 * ("late" ones), and with Drop Bottom the highest numbered killer leaves the rush there to clear.
 *
 * Ported from adm (github.com/undonecoffee/adm, waypoints/BrRoles.kt).
 */
class RoleClaims {
    /** From the settings: how many kill, and your role: null for All boxes (roles off), 0 the door. */
    var settingKilling = 2
    var settingRole: Int? = 2
    var doorKills = DoorKills.Never
    var dropBottom = false

    /** Your name; whether this is master mode; and there, your class's role once the tab list has it. */
    var me: String? = null
    var master = false
    var classRole: Int? = null

    /** What party chat said this run, over the settings. */
    private var chatCount: Int? = null
    private var chatMine: Int? = null
    /** Who has which role, in the order they said so; who said they are on the door. */
    private val taken = LinkedHashMap<String, Int>()
    private var doorClaim: String? = null

    /** Your role before party chat: in master mode your class's, else the setting. All boxes keeps roles off either way. */
    private val baseRole: Int?
        get() {
            val setting = settingRole ?: return null
            return if (master) classRole ?: setting else setting
        }

    /** How many kill: party chat's if it has said, else the setting; 0 (roles off) for All boxes or a role past the team size. */
    val count: Int get() = chatCount ?: baseRole.let { if (it == null || it > settingKilling) 0 else settingKilling }

    /** You are on the door: you said so in chat, or it is your setting and chat hasn't given you a role. */
    val youOnDoor: Boolean get() = doorClaim?.equals(me, ignoreCase = true) ?: (baseRole == 0 && chatMine == null)

    /** Your role (1...): claimed in chat this run, else your setting. None on the door. */
    val mine: Int?
        get() {
            if (youOnDoor) return null
            chatMine?.let { return it }
            return baseRole?.takeIf { it in 1..count }
        }

    /** Roles decide what you see: there is a team size and you have a role or the door. */
    val active: Boolean get() = count > 0 && (youOnDoor || mine != null)

    /** The door runner: who said so in chat, or you by your setting. */
    val doorRunner: String? get() = doorClaim ?: me.takeIf { youOnDoor }

    val fromChat: Boolean get() = chatCount != null || doorClaim != null

    /** The door runner kills in a room: always, or with After Fairy in rooms past fairy ([late]). */
    fun doorerKills(late: Boolean) = doorKills == DoorKills.Always || doorKills == DoorKills.AfterFairy && late

    /** The highest numbered killer has dropped off the rush, in a room past fairy ([late]). */
    fun dropped(late: Boolean) = late && doorKills == DoorKills.AfterFairy && dropBottom && count > 0

    /** That is you: you are not on the rush there. */
    fun youDropped(late: Boolean) = dropped(late) && mine == count

    /** How many the plans are for: those killing, and the door runner too when [doorerKills]. */
    fun planCount(late: Boolean): Int =
        if (count == 0) 0 else count - (if (dropped(late)) 1 else 0) + if (doorerKills(late)) 1 else 0

    /** The role whose boxes are yours: [mine], or on the door when [doorerKills] the last one. None once you dropped. */
    fun playing(late: Boolean): Int? =
        if (youDropped(late)) null else mine ?: planCount(late).takeIf { doorerKills(late) && youOnDoor && it > 0 }

    /** Who has role [role] by party chat. */
    fun holder(role: Int): String? = taken.entries.firstOrNull { it.value == role }?.key

    val doorClaimed: Boolean get() = doorClaim != null

    /** What a party chat claim did. */
    sealed interface Claim {
        val name: String
        val you: Boolean
        data class Door(override val name: String, override val you: Boolean) : Claim
        data class Role(override val name: String, override val you: Boolean, val role: Int, val count: Int, val clash: List<String>) : Claim
    }

    /** A chat line: a role claim is taken note of. What it did, or null if it isn't one (or claims a role past the team size). */
    fun onChat(line: String): Claim? {
        val match = CLAIM.matchEntire(line) ?: return null
        val name = match.groupValues[1]
        val n = match.groupValues[2].toIntOrNull()
        val what = match.groupValues[3]
        val you = name.equals(me, ignoreCase = true)
        // (a different count is a new sync: everyone picks again)
        if (n != null && n != count) {
            taken.clear()
            chatMine = null
        }
        if (n != null) chatCount = n
        if (what == "d") {
            doorClaim = name
            taken.remove(name)
            if (you) chatMine = null
            return Claim.Door(name, you)
        }
        // "!br 2": at the team size already set, in chat or in the settings
        val killing = n ?: chatCount ?: settingKilling
        val role = what.toInt()
        if (role > killing) return null
        chatCount = killing
        taken.remove(name)
        taken[name] = role
        if (doorClaim.equals(name, ignoreCase = true)) doorClaim = null
        if (you) chatMine = role
        return Claim.Role(name, you, role, count, taken.filter { it.value == role && it.key != name }.keys.toList())
    }

    /** The dungeon the claims were for is over: everyone is back on their settings. */
    fun newRun() {
        taken.clear()
        chatCount = null
        chatMine = null
        doorClaim = null
    }

    /** Your role as it stands and where it came from, for debug: "role 2 of 3 (settings)". [late]: past fairy. */
    fun describe(late: Boolean = false): String {
        val from = (if (fromChat) "party chat" else if (master) "class" else "settings") + if (master) ", M7 roles" else ""
        return when {
            count == 0 -> "roles off"
            youOnDoor -> (if (doorerKills(late)) "door (kills, role ${planCount(late)})" else "door") + ", $count killing ($from)"
            youDropped(late) -> "role $mine of $count, dropped to clear past fairy ($from)"
            mine != null -> "role $mine of $count ($from)"
            else -> "no role, $count killing ($from)"
        }
    }

    companion object {
        const val MAX_KILLING = 4

        // "Party > [MVP+] name: !3br 2", "!br d", "!3br d" (no rank bracket for players without one)
        private val CLAIM = Regex("""^Party > (?:\[[^]]*] )?(\w{1,16}): !([2-4])?br ([1-4]|d)$""")

        /** Your role in master mode by class (the site's M7 roles); null for no class yet. */
        fun masterRole(clazz: DungeonClass?): Int? = when (clazz) {
            DungeonClass.Archer -> 1
            DungeonClass.Mage -> 2
            DungeonClass.Berserk -> 3
            DungeonClass.Tank -> 4
            DungeonClass.Healer -> 0
            else -> null
        }
    }
}
