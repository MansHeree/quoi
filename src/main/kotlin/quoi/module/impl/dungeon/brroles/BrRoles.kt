//~ enderman_type

package quoi.module.impl.dungeon.brroles

import net.minecraft.core.BlockPos
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.chat.MutableComponent
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.boss.wither.WitherBoss
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.entity.monster.EnderMan
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import quoi.QuoiMod.logger
import quoi.api.colour.Colour
import quoi.api.colour.withAlpha
import quoi.api.commands.internal.BaseCommand
import quoi.api.events.BlockEvent
import quoi.api.events.ChatEvent
import quoi.api.events.RenderEvent
import quoi.api.events.TickEvent
import quoi.api.events.WorldEvent
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.api.skyblock.dungeon.Dungeon
import quoi.api.skyblock.dungeon.odonscanning.ScanUtils
import quoi.api.skyblock.dungeon.odonscanning.tiles.DoorType
import quoi.api.skyblock.dungeon.odonscanning.tiles.OdonDoor
import quoi.api.skyblock.dungeon.odonscanning.tiles.OdonRoom
import quoi.api.skyblock.dungeon.odonscanning.tiles.RoomState
import quoi.api.skyblock.dungeon.odonscanning.tiles.RoomType
import quoi.module.Module
import quoi.module.settings.UIComponent.Companion.childOf
import quoi.module.settings.UIComponent.Companion.visibleIf
import quoi.utils.ChatUtils
import quoi.utils.ChatUtils.modMessage
import quoi.utils.render.drawFilledBox
import quoi.utils.render.drawText
import quoi.utils.render.drawWireFrameBox
import quoi.utils.skyblock.player.PlayerUtils
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Boxes that group a room's starred mobs, made on undonecoffee.com/brroles and fetched from there.
 *
 * A starred mob whose body overlaps a box where it was first seen belongs to that box (the one it overlaps most); one in
 * no box goes to the nearest box in its room within 5 blocks. A box shows in the room you are in (and on blood rush the
 * one whose door is coming down ahead of you), until every mob it has is dead or the map shows the room cleared.
 *
 * Roles ([RoleClaims]): once the party has said who kills what ("!3br 2" in party chat, or the settings), a room the rush
 * comes into through a door the site has a plan for shows your boxes green, numbered in the order you kill them (the next
 * one filled in), and your stack gold; everyone else's aren't drawn. The door runner ("!br d") sees none while rushing,
 * unless Door kills has them kill. With After Fairy, rooms the rush reaches after fairy use the door runner's plans: the
 * rush reaches fairy when a wither door into or out of fairy falls, or when you walk into fairy on the rush.
 *
 * Ported from adm's BR Roles (github.com/undonecoffee/adm, waypoints/BrWaypoints2.kt and BrRoles.kt), without its box editor.
 */
object BrRoles : Module(
    "BR Roles",
    area = null,
    desc = "Boxes that group a room's starred mobs, shown while any of them is alive. Made on undonecoffee.com/brroles.",
) {
    private val myRole by selector(
        "My role", "Role 2", listOf("All boxes", "Door", "Role 1", "Role 2", "Role 3", "Role 4"),
        desc = "Your blood rush role from undonecoffee.com/brroles: only your boxes show, numbered in kill order with the next one " +
            "filled in, then your stack once yours are dead. Door shows none. All boxes (or a role past the number of killers) " +
            "turns roles off. In master mode the site's M7 roles are used and your class picks the role (Archer 1, Mage 2, " +
            "Berserk 3, Tank 4, Healer the door). Party chat (!br 2, !br d) overrides it for a run."
    )
    private val killers by selector(
        "Killers", "Duo", listOf("Duo", "Trio", "Quad"),
        desc = "How many kill on blood rush, not counting the door runner. Party chat (!3br 2) overrides it for a run."
    )
    private val doorKills by selector(
        "Door kills", DoorKills.Never,
        desc = "When the door runner kills too, by the site's Doorer kills roles: one more role than Killers (the door runner's, " +
            "the last), and each room's plan goes by its wither door as well as the door the rush came in by. Never, Always, or " +
            "After Fairy: only in the rooms the rush reaches after fairy."
    )
    private val dropBottom by switch(
        "Drop bottom after fairy",
        desc = "Once the rush reaches fairy, the killer with the highest role number gets a Clear! title and leaves the rush to " +
            "clear. The rest go on with one killer fewer and the door runner killing: quad up to fairy, then trio with the door."
    ).visibleIf { doorKills.selected == DoorKills.AfterFairy }
    private val recolourDone by switch(
        "Recolour done boxes", desc = "A done box stays up in the done colour, its number greyed, instead of disappearing."
    )
    private val doneColour by colourPicker(
        "Done colour", Colour.RGB(121, 255, 121, 166 / 255f), true,
        desc = "Colour of a done box. Its alpha fades the outline; Fill opacity still sets the faces."
    ).childOf(::recolourDone)
    private val opacity by slider(
        "Fill opacity", 0.03f, 0f, 1f, 0.01f, desc = "How solid the boxes' faces are. The next of yours to kill is filled in more."
    )
    private val nextOnly by switch(
        "Next box only", desc = "Shows only the next box to kill: your lowest number still alive (without roles, the room's lowest " +
            "box number). The next number shows once it's done; with roles your stack shows once yours are all dead."
    )
    private val colourNext by switch(
        "Colour next box", desc = "Draws the next box to kill, the lowest number still alive, in its own colour so you can see where to start."
    )
    private val nextColour by colourPicker("Next colour", Colour.MINECRAFT_AQUA, true, desc = "Colour of the next box to kill.").childOf(::colourNext)
    private val spawnMarkers by switch("Starred mobs spawn", desc = "Marks where each starred mob was first seen, flat on the floor.")
    private val spawnColour by colourPicker("Spawn colour", Colour.WHITE, true, desc = "Colour of the spawn marks.").childOf(::spawnMarkers)
    private val allRooms by switch("All rooms", desc = "Shows boxes in every room. Off, only in rooms the blood rush went through.")
    private val debug by switch(
        "Debug", desc = "Says in chat, for each room the rush comes into: the door it came in by, your role, and the boxes it shows you."
    )

    private val roles = RoleClaims()

    // --- the site's copies ---------------------------------------------------------------------------------------------

    private var book = BrPlanBook.EMPTY
    /** The site's boxes by room, each x1 y1 z1 x2 y2 z2 n in the room's own coordinates (see [BrBoxes]). */
    private var siteBoxes: Map<String, List<IntArray>> = emptyMap()
    // (fetched from the site this launch; a fetch going)
    private var boxesFetched = false
    private var rolesFetched = false
    private var boxesPending = false
    private var rolesPending = false

    // --- boxes in the world --------------------------------------------------------------------------------------------

    private val boxes = mutableListOf<BrBox>()
    /** Each room whose boxes are in the world, and the rotation and clay block they were placed by. */
    private val placedRooms = HashMap<String, String>()
    /** Bumped whenever [boxes] changes, so mobs' boxes are worked out again. */
    private var boxesVersion = 0

    // --- starred mobs --------------------------------------------------------------------------------------------------

    /** A starred mob: where it was first seen, the mob and name tag entities while in view, and whether it has died. */
    private class Mob(val spawn: AABB, val x: Double, val y: Double, val z: Double, val room: String?, var entity: Entity?, var tag: Entity?) {
        var dead = false
        /** The tick its name tag went, if it has: the same tick as the mob means it died. */
        var tagGoneAt: Int? = null
        var box: BrBox? = null
        var boxVersion = -1
    }

    private val mobs = mutableListOf<Mob>()
    private val byId = HashMap<Int, Mob>()
    private var ticks = 0

    // (Odin's Highlight: which name tags are starred mobs)
    private val MOB_NAMES = listOf(
        "Lurker", "Dreadlord", "Souleater", "Zombie", "Skeleton", "Skeletor", "Sniper", "Super Archer", "Spider", "Fels",
        "Withermancer", "Lost Adventurer", "Angry Archaeologist", "Frozen Adventurer",
    )
    private val STARRED = Regex("^.*✯ .*\\d{1,3}(?:,\\d{3})*(?:\\.\\d+)?.?❤$")
    private val CONTROL_CODES = Regex("§.")

    private const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
    private const val BLOOD_DOOR = "The BLOOD DOOR has been opened!"
    private val WITHER_DOOR = Regex("""^\w+ opened a WITHER door!$""")

    // How far off a mob can vanish and still count as killed; see [watchDeaths].
    private const val DIES_WITH_TAG = 48.0
    private const val DIES_ALONE = 32.0

    // --- blood rush ----------------------------------------------------------------------------------------------------

    /** Between the dungeon starting and the blood door opening. */
    private var rushing = false
    /** The room the rush is heading into: the one behind the door that last started falling. */
    private var rushRoom: String? = null
    /** Rooms the rush has already been through, so a door's far side can be told from its near. */
    private val rushed = HashSet<String>()
    /** Waiting for the start door: the first rush door, the one out of Entrance. */
    private var startDoor = false
    private val barriers = mutableListOf<Pair<Int, Int>>()
    /** A wither door's line this run: doors falling from then on are the rush's, not the start's (fairy's own falls then). */
    private var witherSeen = false
    /** The rooms the rush had been through when it reached fairy; null before. Every other room is past fairy ([late]). */
    private var beforeFairy: Set<String>? = null
    /** Rooms either side of a wither or blood door the map or world has shown this run (open, the map turns them normal). */
    private val witherSides = HashSet<String>()
    /** Rooms on the rush's path, and the door each is entered by (world x, z; none for Entrance). */
    private var path: Map<String, Pair<Int, Int>?> = emptyMap()
    /** Each room on the rush path and its door out along it: its wither door (Blood's room, the blood door). */
    private var exits: Map<String, Pair<Int, Int>> = emptyMap()
    /** Every room the layout reaches, and its door on Entrance's side: what its roles go by off the rush too. */
    private var entrances: Map<String, Pair<Int, Int>> = emptyMap()
    /** Each room behind a wither door seen falling, and that door. */
    private val entryDoors = HashMap<String, Pair<Int, Int>>()
    /** Each room you walked into, and the doorway you last came in through. */
    private val walkedIn = HashMap<String, Pair<Int, Int>>()
    private var myTile: Pair<Int, Int>? = null
    /** Rooms already told they have no roles for this door and team size, once each per run (Debug). */
    private val noPlanSaid = HashSet<String>()
    private var lastRoom: String? = null
    private var tracedRoom: String? = null
    /** The world being left was a dungeon: its party chat roles are done with. */
    private var wasInDungeon = false

    private val PURPLE = Colour.MINECRAFT_DARK_PURPLE
    private val GOLD = Colour.MINECRAFT_GOLD
    private val GREEN = Colour.MINECRAFT_GREEN

    init {
        on<WorldEvent.Change> {
            loadSite()
            if (wasInDungeon) roles.newRun()
            wasInDungeon = false
            entryDoors.clear(); noPlanSaid.clear(); walkedIn.clear(); myTile = null
            boxes.clear(); placedRooms.clear(); boxesVersion++; mobs.clear(); byId.clear()
            rushing = false; rushRoom = null; rushed.clear(); startDoor = false; barriers.clear(); witherSides.clear()
            path = emptyMap(); exits = emptyMap(); entrances = emptyMap(); lastRoom = null; tracedRoom = null
            beforeFairy = null; witherSeen = false
        }

        // Party chat claims, and the rush: it starts with the dungeon, each wither door starts falling on its line, and it
        // ends at the blood door. Read even when another mod hides the line.
        on<ChatEvent.Packet>(Priority.HIGHEST, acceptCancelled = true) {
            syncSettings()
            val claim = roles.onChat(unformatted)
            if (claim != null) tellClaim(claim) else onRushChat(unformatted)
        }

        // A door starting to fall: its blocks all turn to barrier on one tick, sometimes before its chat line, so every
        // burst on the rush counts, not only those just after a line.
        on<BlockEvent.Update> {
            if (rushing && updated.block == Blocks.BARRIER && old.block != Blocks.BARRIER) barriers += pos.x to pos.z
        }

        on<TickEvent.End> {
            syncSettings()
            if (!Dungeon.inDungeons) return@on
            wasInDungeon = true
            ticks++
            if (barriers.size >= DoorBlocks.DOOR_BLOCKS) for (door in DoorBlocks.doors(barriers)) doorFalling(tileRoom(door.a), tileRoom(door.b), door)
            barriers.clear()
            if (ticks % 10 == 0) mapPath()
            trackMyDoor()
            // (walking into fairy on the rush: it has been reached, whether its doors were seen falling or not)
            if (rushing && beforeFairy == null) ScanUtils.currentRoom?.takeIf { it.data.type == RoomType.FAIRY && onRush(nameOf(it)) }?.let { reachFairy() }
            if (debug && (rushing || allRooms)) ScanUtils.currentRoom?.let(::nameOf)?.let { if (it != lastRoom) { lastRoom = it; debugRoom(it) } }
            if (debug) traceRoom()
            loadRooms()
            if (Dungeon.inClear) findStarred()
            watchDeaths()
        }

        on<RenderEvent.World> {
            if (!Dungeon.inDungeons) return@on
            for ((box, colour, label, next, done) in drawn()) {
                val bb = box.aabb
                val top = Vec3((bb.minX + bb.maxX) / 2, bb.maxY + 0.6, (bb.minZ + bb.maxZ) / 2)
                // Done (Recolour done boxes): a whole box in the done colour, its number greyed, never "next".
                if (done && recolourDone) {
                    ctx.drawFilledBox(bb, doneColour.withAlpha(opacity), depth = false)
                    ctx.drawWireFrameBox(bb, doneColour, 3f, depth = false)
                    ctx.drawText(Component.literal("§7" + label.replace(CONTROL_CODES, "")), top, scale = 1.5f, depth = false)
                    continue
                }
                // Seen through walls; the faces faint enough to walk through without noticing, the next of yours filled in more.
                val fill = if (next) minOf(1f, maxOf(opacity * 3, opacity + 0.15f)) else opacity
                // (Colour next box: the next to kill, box and number, in the next colour)
                val nextColoured = next && colourNext
                val boxColour = if (nextColoured) nextColour else colour
                ctx.drawFilledBox(bb, boxColour.withAlpha(fill), depth = false)
                ctx.drawWireFrameBox(bb, boxColour, 3f, depth = false)
                val text = if (nextColoured) Component.literal(label.replace(CONTROL_CODES, "")).withColor(nextColour.rgb) else Component.literal(label)
                ctx.drawText(text, top, scale = 1.5f, depth = false)
            }
            if (spawnMarkers) for (mob in mobs) {
                // (flat on the floor, lifted a hair so it doesn't flicker into the block)
                val y = mob.y + 0.02
                ctx.drawWireFrameBox(AABB(mob.x - 0.5, y, mob.z - 0.5, mob.x + 0.5, y, mob.z + 0.5), spawnColour, 3f, depth = true)
            }
        }

        // /brrole: who has what. /brrole 3 2: take role 2 with 3 killing ("!3br 2" in party chat). /brrole door: on the door.
        val cmd = BaseCommand("brrole") { syncSettings(); status() }
        cmd.sub("door") { syncSettings(); claimDoor() }.description("Says you're on the door in party chat (!br d).")
        for (n in 2..RoleClaims.MAX_KILLING) {
            cmd.sub("$n") { role: Int -> claim(n, role) }.description("Takes a role with $n killing (says !${n}br <role> in party chat).")
        }
        cmd.sub("reload") { loadSite(force = true) }.description("Fetches the site's boxes and roles again.")
        cmd.register()
    }

    override fun onEnable() {
        loadSite()
        super.onEnable()
    }

    private fun syncSettings() {
        roles.settingKilling = when (killers.selected) { "Trio" -> 3; "Quad" -> 4; else -> 2 }
        roles.settingRole = when (val role = myRole.selected) {
            "All boxes" -> null
            "Door" -> 0
            else -> role.removePrefix("Role ").toIntOrNull()
        }
        roles.doorKills = doorKills.selected
        roles.dropBottom = dropBottom
        roles.me = mc.player?.name?.string
        roles.master = Dungeon.floor?.isMM == true
        roles.classRole = RoleClaims.masterRole(Dungeon.dungeonTeammates.firstOrNull { it.name.equals(roles.me, ignoreCase = true) }?.clazz)
    }

    // --- the site ------------------------------------------------------------------------------------------------------

    /** Puts the kept copies in place until the site answers, and asks the site (once a launch, until a fetch works). */
    private fun loadSite(force: Boolean = false) {
        if (siteBoxes.isEmpty()) BrSite.cached(BrSite.Doc.Boxes)?.let { adoptBoxes(it, fromSite = false) }
        if (book === BrPlanBook.EMPTY) BrSite.cached(BrSite.Doc.Roles)?.let { adoptRoles(it, fromSite = false) }
        if ((force || !boxesFetched) && !boxesPending) {
            boxesPending = true
            BrSite.fetch(BrSite.Doc.Boxes, failed = { boxesPending = false; if (force) modMessage("§dBR §cCouldn't fetch the boxes: $it") }) {
                boxesPending = false
                adoptBoxes(it, fromSite = true, loud = force)
            }
        }
        if ((force || !rolesFetched) && !rolesPending) {
            rolesPending = true
            BrSite.fetch(BrSite.Doc.Roles, failed = { rolesPending = false; if (force) modMessage("§dBR §cCouldn't fetch the roles: $it") }) {
                rolesPending = false
                adoptRoles(it, fromSite = true, loud = force)
            }
        }
    }

    /** Takes a copy of the site's boxes; a bad one leaves the boxes as they were (and the next world load tries again). */
    private fun adoptBoxes(body: String, fromSite: Boolean, loud: Boolean = false) {
        val (rooms, updatedAt) = BrBoxes.parse(body) ?: return logger.warn("[BR Roles] the site's boxes couldn't be read")
        if (fromSite) {
            boxesFetched = true
            BrSite.keep(BrSite.Doc.Boxes, body)
        }
        siteBoxes = rooms
        // (put back from the new copy)
        boxes.clear()
        placedRooms.clear()
        boxesVersion++
        val count = rooms.values.sumOf { it.size }
        logger.info("[BR Roles] boxes from the {}: {} rooms, {} boxes (updated {})", if (fromSite) "site" else "kept copy", rooms.size, count, updatedAt)
        if (loud) modMessage("§dBR §7boxes: §f${rooms.size} §7rooms, §f$count §7boxes")
    }

    private fun adoptRoles(body: String, fromSite: Boolean, loud: Boolean = false) {
        val parsed = BrPlanBook.parse(body) ?: return logger.warn("[BR Roles] the site's roles couldn't be read")
        book = parsed
        if (fromSite) {
            rolesFetched = true
            BrSite.keep(BrSite.Doc.Roles, body)
        }
        logger.info("[BR Roles] roles from the {}: {} rooms", if (fromSite) "site" else "kept copy", parsed.roomCount)
        if (loud) modMessage("§dBR §7roles: §f${parsed.roomCount} §7rooms")
    }

    // --- roles in chat -------------------------------------------------------------------------------------------------

    private fun tellClaim(claim: RoleClaims.Claim) {
        val line: MutableComponent = when (claim) {
            is RoleClaims.Claim.Door -> Component.literal(
                if (claim.you) "§dBR §7you are on the §6door" else "§dBR §f${claim.name} §7is on the §6door"
            )
            is RoleClaims.Claim.Role -> Component.literal(
                if (claim.you) "§dBR §7you are role §f${claim.role} §7of §f${claim.count}"
                else "§dBR §f${claim.name} §7is role §f${claim.role} §7of §f${claim.count}"
            ).also { if (claim.clash.isNotEmpty()) it.append(Component.literal(" §c(so is ${claim.clash.joinToString()})")) }
        }
        offer(line, claim.you)
        modMessage(line)
    }

    /** The free roles (and the door) as buttons, for anyone who hasn't taken one. */
    private fun offer(line: MutableComponent, you: Boolean) {
        if (you || roles.mine != null || roles.youOnDoor || roles.count == 0) return
        line.append(Component.literal(" §7- yours:"))
        for (r in 1..roles.count) {
            val holder = roles.holder(r)
            line.append(
                if (holder != null) Component.literal(" §8[$r]").withStyle { it.withHoverEvent(HoverEvent.ShowText(Component.literal("§7Taken by §f$holder"))) }
                else ChatUtils.button(" §a[$r]", "/brrole ${roles.count} $r", "§7Say §f!${roles.count}br $r §7in party chat")
            )
        }
        if (!roles.doorClaimed) line.append(ChatUtils.button(" §6[door]", "/brrole door", "§7Say §f!br d §7in party chat"))
    }

    /** Takes role [role] of [n] for the party: says so in party chat, which everyone (you too) reads back. */
    private fun claim(n: Int, role: Int) {
        if (n !in 2..RoleClaims.MAX_KILLING || role !in 1..n) return modMessage("§c2 to ${RoleClaims.MAX_KILLING} kill (the door runner is extra): /brrole 3 2")
        ChatUtils.command("pc !${n}br $role")
    }

    private fun claimDoor() = ChatUtils.command(if (roles.count > 0) "pc !${roles.count}br d" else "pc !br d")

    /** The roles as they stand, for /brrole with nothing after it. */
    private fun status() {
        if (roles.count == 0 && roles.doorRunner == null) {
            return modMessage("§dBR §7no roles yet. §f/brrole <killing> <role>§7 or §f/brrole door§7, or §f!3br 2§7 / §f!br d§7 in party chat.")
        }
        val who = (1..roles.count).joinToString("§7, ") { r -> "§f$r §7${roles.holder(r) ?: "§8free"}" }
        val door = roles.doorRunner?.let { "§6door §7$it" } ?: "§6door §8unknown"
        val from = if (roles.fromChat) "§8(party chat)" else "§8(settings)"
        modMessage("§dBR §7${roles.count} killing $from§7: $who§7, $door" + (roles.mine?.let { " §7- you §f$it" } ?: ""))
    }

    // --- the rush ------------------------------------------------------------------------------------------------------

    private fun onRushChat(msg: String) {
        if (!Dungeon.inDungeons) return
        when {
            msg == MORT -> { rushing = true; rushRoom = null; rushed.clear(); startDoor = true; beforeFairy = null; witherSeen = false }
            // A wither door means the start door has been and gone, whether its blocks were seen or not. Its blocks can
            // fall a tick before the line: a door into fairy already taken is fairy reached.
            rushing && WITHER_DOOR.matches(msg) -> {
                startDoor = false
                witherSeen = true
                if (beforeFairy == null && room(rushRoom)?.data?.type == RoomType.FAIRY) reachFairy()
            }
            msg == BLOOD_DOOR -> { rushing = false; rushRoom = null }
        }
    }

    /** Whether a room is past fairy on the rush: Door kills After Fairy plans go by it. */
    private fun late(name: String?): Boolean = beforeFairy.let { it != null && name !in it }

    /** The rush has reached fairy: the rooms after it are late, and with Drop bottom the bottom killer leaves to clear. */
    private fun reachFairy() {
        beforeFairy = HashSet(rushed)
        if (debug) modMessage("§dBR debug §7the rush reached fairy §8(after ${rushed.size} rooms)")
        if (roles.youDropped(true)) {
            PlayerUtils.setTitle("§cClear!", playSound = true, stayAlive = 40)
            modMessage("§dBR §7past fairy: you leave the rush §8- §fClear!")
        }
    }

    /**
     * A door started falling between two rooms. The start door is the one out of Entrance; after that it's whichever side
     * the rush hasn't been through yet (past fairy too, which the rush walks through by fairy's own open door).
     */
    private fun doorFalling(a: OdonRoom?, b: OdonRoom?, door: DoorBlocks.Door) {
        val sides = listOfNotNull(a, b)
        if (startDoor) {
            // (at the start other doors come down too, fairy's; the rush's is the one out of Entrance)
            val entrance = sides.firstOrNull { it.data.type == RoomType.ENTRANCE } ?: return
            rushed += nameOf(entrance) ?: return
            startDoor = false
        }
        // (a wither door into or out of fairy: the rooms from here on are past it)
        if (witherSeen && beforeFairy == null && sides.any { it.data.type == RoomType.FAIRY }) reachFairy()
        val next = sides.filter { nameOf(it).let { n -> n != null && n !in rushed } }.minByOrNull { if (it.data.type == RoomType.FAIRY) 1 else 0 } ?: return
        val name = nameOf(next) ?: return
        rushRoom = name
        rushed += name
        entryDoors[name] = DoorBlocks.between(door.a, door.b)
    }

    /** Whether a room is on the blood rush: on the map's path, or behind a wither door seen falling. */
    private fun onRush(name: String?) = name != null && (name in path || name in rushed)

    /**
     * The blood rush's path. A dungeon's rooms join up as a tree (one way between any two), and every wither door and the
     * blood door is on the way from Entrance to Blood. So the rush's rooms are the ones on the way from Entrance to each of
     * those doors (and to Blood), each entered by its door on Entrance's side. The doors come from the world
     * ([worldDoors]), which has the whole dungeon from the start as far as it's loaded, and from the map.
     */
    private fun mapPath() {
        val links = HashMap<OdonRoom, MutableList<Pair<OdonRoom, Pair<Int, Int>>>>()
        val ends = HashSet<OdonRoom>()
        fun link(a: OdonRoom, b: OdonRoom, at: Pair<Int, Int>, wither: Boolean) {
            if (a === b) return
            if (wither) {
                ends += a
                ends += b
                nameOf(a)?.let(witherSides::add)
                nameOf(b)?.let(witherSides::add)
            }
            links.getOrPut(a) { mutableListOf() } += b to at
            links.getOrPut(b) { mutableListOf() } += a to at
        }
        worldDoors(::link)
        // (the map's: rooms on the grid's even cells, the doors between them)
        for (row in 0..10) for (col in 0..10) {
            if (row % 2 == col % 2) continue
            val door = ScanUtils.grid[row * 11 + col] as? OdonDoor ?: continue
            val a = if (col % 2 == 1) cell(row, col - 1) else cell(row - 1, col)
            val b = if (col % 2 == 1) cell(row, col + 1) else cell(row + 1, col)
            link(a ?: continue, b ?: continue, door.pos.x to door.pos.z, door.type == DoorType.WITHER || door.type == DoorType.BLOOD)
        }
        val entrance = links.keys.firstOrNull { it.data.type == RoomType.ENTRANCE } ?: return
        // Out from Entrance: each room's way back, and the door it's entered by.
        val back = HashMap<OdonRoom, Pair<OdonRoom, Pair<Int, Int>>>()
        val queue = ArrayDeque(listOf(entrance))
        while (queue.isNotEmpty()) {
            val r = queue.removeFirst()
            for ((next, at) in links[r].orEmpty()) if (next !== entrance && next !in back) {
                back[next] = r to at
                queue += next
            }
        }
        ends += links.keys.filter { it.data.type == RoomType.BLOOD || nameOf(it).let { n -> n != null && (n in rushed || n in witherSides) } }
        val out = HashMap<String, Pair<Int, Int>?>()
        val outOf = HashMap<String, Pair<Int, Int>>()
        nameOf(entrance)?.let { out[it] = null }
        for (end in ends) {
            var r = end
            while (r !== entrance) {
                val (prev, at) = back[r] ?: break
                nameOf(r)?.let { out[it] = at }
                nameOf(prev)?.let { outOf[it] = at }
                r = prev
            }
        }
        path = out
        exits = outOf
        entrances = back.entries.mapNotNull { (r, b) -> nameOf(r)?.let { it to b.second } }.toMap()
    }

    /**
     * The doorways between neighbouring rooms, read from the world: where two tiles of different rooms meet, the doorway is
     * halfway between their centres, and it's there if the two rows either side of the gap are open at head height (air, or
     * a wither or blood door's blocks). Coal or red terracotta there is a wither or blood door. Unloaded tiles are left to
     * the map.
     */
    private fun worldDoors(link: (OdonRoom, OdonRoom, Pair<Int, Int>, Boolean) -> Unit) {
        val level = mc.level ?: return
        val red = Blocks.DYED_TERRACOTTA.red()
        for (tz in 0..5) for (tx in 0..5) for ((dx, dz) in STEPS) {
            if (tx + dx > 5 || tz + dz > 5) continue
            val a = tileRoom(tx to tz) ?: continue
            val b = tileRoom(tx + dx to tz + dz) ?: continue
            if (a === b) continue
            val gx = -185 + 16 * (2 * tx + dx)
            val gz = -185 + 16 * (2 * tz + dz)
            val cells = listOf(-2, -1, 1, 2).flatMap { d -> listOf(70, 71).map { y -> BlockPos(gx + d * dx, y, gz + d * dz) } }
            if (!cells.all { level.isLoaded(it) }) continue
            val states = cells.map { level.getBlockState(it) }
            if (!states.all { it.isAir || it.block == Blocks.BARRIER || it.block == Blocks.COAL_BLOCK || it.block == red }) continue
            link(a, b, gx to gz, states.any { it.block == Blocks.COAL_BLOCK || it.block == red })
        }
    }

    private val STEPS = listOf(1 to 0, 0 to 1)

    /**
     * The door a room is entered by, for its roles: the one you last walked in through. Before you have (the next room
     * while its door comes down), or if you leapt in, the rush path's door, the wither door seen falling into it, or else
     * its door on Entrance's side.
     */
    private fun entryOf(name: String) = walkedIn[name] ?: path[name] ?: entryDoors[name] ?: entrances[name]

    /**
     * Your own steps between rooms: from one room's tile into the next tile over, belonging to another room, is through the
     * doorway between them. A jump of more than one tile (a leap, a pearl) is no door.
     */
    private fun trackMyDoor() {
        val p = mc.player ?: return
        val t = Math.floorDiv(p.blockX + 201, 32) to Math.floorDiv(p.blockZ + 201, 32)
        val was = myTile
        if (was == t) return
        val room = tileRoom(t)?.let(::nameOf) ?: return
        myTile = t
        val from = was?.let(::tileRoom)?.let(::nameOf) ?: return
        if (from == room || abs(was.first - t.first) + abs(was.second - t.second) != 1) return
        walkedIn[room] = DoorBlocks.between(was, t)
    }

    // --- rooms ---------------------------------------------------------------------------------------------------------

    /** A room's name once it's known which room it is; null for one only seen on the map. */
    private fun nameOf(room: OdonRoom): String? = room.name.takeIf { room.identified }

    private fun room(name: String?): OdonRoom? = name?.let { n -> ScanUtils.scannedRooms.firstOrNull { it.identified && it.name == n } }

    /** A room worked out well enough to turn room coordinates into world ones: every tile found, rotation and clay known. */
    private fun placed(name: String): OdonRoom? = room(name)?.takeIf { it.ready }

    private fun cell(row: Int, col: Int): OdonRoom? = if (row !in 0..10 || col !in 0..10) null else ScanUtils.grid[row * 11 + col] as? OdonRoom

    private fun tileRoom(t: Pair<Int, Int>): OdonRoom? = cell(t.second * 2, t.first * 2)

    /** The room's wither door in its own coordinates (Door kills plans go by it), if the rush path has it. */
    private fun witherOf(name: String, room: OdonRoom): Pair<Int, Int>? =
        exits[name]?.let { room.getRelativeCoords(BlockPos(it.first, 0, it.second)) }?.let { it.x to it.z }

    /** Puts each room's boxes into the world once the room is worked out, and again if its placement changes. */
    private fun loadRooms() {
        for (room in ScanUtils.scannedRooms) {
            if (!room.ready) continue
            val name = nameOf(room) ?: continue
            val list = siteBoxes[name] ?: continue
            val placement = "${room.rotation}|${room.clayPos}"
            if (placedRooms[name] == placement) continue
            boxes.removeAll { it.room == name }
            list.forEachIndexed { i, r ->
                val a = room.getRealCoords(BlockPos(r[0], r[1], r[2]))
                val b = room.getRealCoords(BlockPos(r[3], r[4], r[5]))
                boxes += BrBox(
                    minOf(a.x, b.x), minOf(a.y, b.y), minOf(a.z, b.z),
                    maxOf(a.x, b.x) + 1, maxOf(a.y, b.y) + 1, maxOf(a.z, b.z) + 1,
                    name, i + 1,
                )
            }
            placedRooms[name] = placement
            boxesVersion++
        }
    }

    // --- starred mobs --------------------------------------------------------------------------------------------------

    private fun findStarred() {
        val level = mc.level ?: return
        for (tag in level.entitiesForRendering()) {
            if (tag !is ArmorStand || !tag.isAlive) continue
            val name = tag.name.string
            if (MOB_NAMES.none { it in name } || !STARRED.matches(name)) continue
            val mob = level.getEntities(tag, tag.boundingBox.move(0.0, -1.0, 0.0)) { isMob(it) }.firstOrNull() ?: continue
            val known = byId[mob.id]
            if (known != null) {
                // (back in view: Hypixel keeps a mob's id when it comes back into range)
                if (known.entity == null && !known.dead) known.entity = mob
                if (known.tag !== tag) {
                    known.tag = tag
                    known.tagGoneAt = null
                }
                continue
            }
            val m = Mob(mob.boundingBox, mob.x, mob.y, mob.z, ScanUtils.getRoomFromPos(mob.x, mob.z)?.let(::nameOf), mob, tag)
            mobs += m
            byId[mob.id] = m
        }
    }

    /**
     * Whether a mob died. Hypixel sends no death for starred mobs: the mob and its name tag are simply removed, on the same
     * tick. Going out of view removes them too, but further away, and a name tag also vanishes on its own from about 16
     * blocks while the mob stays. So a mob is dead when it's removed within 48 blocks on the same tick as its tag, or within
     * 32 blocks at all. Removed further off, it's only out of view, and picked up again when it comes back.
     */
    private fun watchDeaths() {
        val player = mc.player ?: return
        for (mob in mobs) {
            val tag = mob.tag
            if (tag != null && tag.isRemoved && mob.tagGoneAt == null) mob.tagGoneAt = ticks
        }
        for (mob in mobs) {
            val e = mob.entity ?: continue
            if (!e.isRemoved) continue
            val d = hypot(player.x - e.x, player.z - e.z)
            val withTag = mob.tagGoneAt?.let { ticks - it <= 1 } == true
            if (d < DIES_WITH_TAG && (withTag || d < DIES_ALONE)) mob.dead = true
            mob.entity = null
            mob.tag = null
        }
    }

    /**
     * What can sit under a starred tag: Odin's Highlight rule, except for Fels. A Fel is an enderman, invisible until it
     * wakes but for its head, so an enderman counts whether it can be seen or not.
     */
    private fun isMob(e: Entity): Boolean = when (e) {
        is ArmorStand -> false
        is WitherBoss -> false
        is EnderMan -> true
        is Player -> e.uuid.version() == 2 && e != mc.player
        else -> !e.isInvisible
    }

    private fun boxOf(mob: Mob): BrBox? {
        if (mob.boxVersion != boxesVersion) {
            mob.box = BrBoxes.claim(mob.spawn, mob.room, boxes)
            mob.boxVersion = boxesVersion
        }
        return mob.box
    }

    // --- what's drawn --------------------------------------------------------------------------------------------------

    /** The rooms whose boxes can show: the one you're in, and on blood rush the one ahead. Without All rooms, only rush rooms. */
    private fun shownRooms(): List<OdonRoom> =
        listOfNotNull(ScanUtils.currentRoom, rushRoom?.takeIf { rushing }?.let(::room))
            .distinctBy { it.name }
            .filter { allRooms || onRush(nameOf(it)) }

    /**
     * The boxes up: in [shownRooms] the map doesn't show cleared, each until every mob it has is known dead (and before any
     * of its mobs are in view, too).
     */
    private fun shown(): List<BrBox> {
        val claimed = HashSet<BrBox>()
        val alive = HashSet<BrBox>()
        for (mob in mobs) {
            val box = boxOf(mob) ?: continue
            claimed += box
            if (!mob.dead) alive += box
        }
        val open = shownRooms().filter { it.data.state != RoomState.CLEARED && it.data.state != RoomState.GREEN }.mapNotNullTo(HashSet(), ::nameOf)
        return boxes.filter { it.room in open && (it !in claimed || it in alive) }
    }

    /** A box as drawn: its colour, the label over it, whether it's the next of yours to kill, and whether it's done. */
    private data class Drawn(val box: BrBox, val colour: Colour, val label: String, val next: Boolean, val done: Boolean)

    /**
     * The boxes to draw. With roles, in a room the site has a plan for: yours green, numbered in kill order (the next one
     * filled in), your stack gold, others' not drawn, and the door runner sees none; boxes the plan leaves to nobody show
     * plain. Without roles, or with no plan for the door the rush came in by, every box purple with its number.
     * Next box only: of the numbered boxes still alive only the next shows (your stack once yours are all dead); without
     * roles the box numbers are the order then, and for Colour next box.
     */
    private fun drawn(): List<Drawn> {
        val out = ArrayList<Drawn>()
        val live = shown()
        val liveSet = live.toHashSet()
        val all = if (recolourDone) shownRooms().mapNotNullTo(HashSet(), ::nameOf).let { names -> boxes.filter { it.room in names } } else live
        for ((room, list) in all.groupBy { it.room }) {
            val late = late(room)
            // (dropped off the rush to clear: roles are off for you there)
            val plan = if (!roles.active || roles.youDropped(late)) null else planOf(room)
            if (plan == null) {
                // (no roles here: the lowest box number still alive is the next)
                val next = if (nextOnly || colourNext) list.filter { it in liveSet }.minByOrNull { it.number } else null
                for (b in list) if (!hidden(b, next, liveSet)) out += Drawn(b, PURPLE, "§d${b.number}", b === next, b !in liveSet)
                continue
            }
            val role = roles.playing(late) ?: continue
            val looks = list.map { it to plan.look(it.number, role) }
            val mine = looks.mapNotNull { (b, l) -> (l as? BrLook.Mine)?.let { b to it.order } }.sortedBy { it.second }
            // (the next to kill: your first box still alive)
            val next = mine.firstOrNull { it.first in liveSet }?.first
            for ((b, order) in mine) if (!hidden(b, next, liveSet)) out += Drawn(b, GREEN, "§a$order", b === next, b !in liveSet)
            if (!nextOnly || next == null) for ((b, l) in looks) if (l is BrLook.Stack) out += Drawn(b, GOLD, "§6stack", false, b !in liveSet)
            for ((b, l) in looks) if (l == null) out += Drawn(b, PURPLE, "§d${b.number}", false, b !in liveSet)
        }
        return out
    }

    /** Next box only: a numbered box still alive that isn't [next] waits its turn (done ones still show if recoloured). */
    private fun hidden(box: BrBox, next: BrBox?, live: Set<BrBox>) = nextOnly && box in live && box !== next

    /**
     * The site's plan for a room: the one for the door the rush came in through and the number killing. A miniboss room's
     * one box is everyone's, from any door.
     */
    private fun planOf(name: String): BrPlan? {
        val late = late(name)
        if (book.isMini(name)) {
            val all = boxes.filter { it.room == name }.map { it.number }
            val n = maxOf(1, roles.planCount(late))
            return BrPlan(List(n) { all }, List(n) { emptyList() })
        }
        if (roles.count == 0) return null
        val door = entryOf(name) ?: return null
        val room = placed(name) ?: return null
        val rel = room.getRelativeCoords(BlockPos(door.first, 0, door.second))
        val plan = book.plan(name, rel.x to rel.z, witherOf(name, room), roles.planCount(late), roles.master, roles.doorerKills(late))
        if (plan == null && debug && noPlanSaid.add("$name $door $late")) {
            modMessage("§dBR §7no roles for §f$name §7from this door with §f${roles.planCount(late)} §7on the plan yet §8- every box shows")
        }
        return plan
    }

    // --- debug ---------------------------------------------------------------------------------------------------------

    /** For Debug: the room you walked into on the rush, its door, your role, and what it shows you. */
    private fun debugRoom(name: String) {
        val door = entryOf(name)
            ?: return modMessage("§dBR debug §f$name §8- " + if (onRush(name)) "on the rush, door not known yet" else "not on the rush path")
        val how = when {
            walkedIn[name] != null -> "you walked in"
            path[name] != null -> "rush path"
            entryDoors[name] != null -> "wither door seen falling"
            else -> "off the rush, Entrance side"
        }
        val room = placed(name)
        val rel = room?.getRelativeCoords(BlockPos(door.first, 0, door.second))
        val at = "§f$name §7by door §f${door.first}, ${door.second}" + (rel?.let { " §8(room ${it.x}, ${it.z})" } ?: " §8(room not placed yet)") + " §8- $how"
        val late = late(name)
        val role = "§7you: §f" + roles.describe(late) + if (late) " §8(past fairy)" else ""
        val inRoom = boxes.filter { it.room == name }
        val wither = room?.let { witherOf(name, it) }
        val plan = if (!roles.active || rel == null) null
            else if (book.isMini(name)) planOf(name)
            else book.plan(name, rel.x to rel.z, wither, roles.planCount(late), roles.master, roles.doorerKills(late))
        val shows = when {
            inRoom.isEmpty() -> "§8no boxes in this room"
            !roles.active -> "§7showing §fall ${inRoom.size}"
            roles.youDropped(late) -> "§7you left the rush to clear §8- showing §fall ${inRoom.size}"
            plan == null -> "§7no plan" + (if (roles.doorerKills(late) && wither == null) " §8(wither door not known)" else "") + " §8- showing §fall ${inRoom.size}"
            roles.playing(late) == null -> "§7on the door §8- showing §fnone"
            else -> {
                val looks = inRoom.map { it.number to plan.look(it.number, roles.playing(late)) }
                val mine = looks.mapNotNull { (n, l) -> (l as? BrLook.Mine)?.let { n to it.order } }.sortedBy { it.second }.map { it.first }
                val stack = looks.filter { it.second is BrLook.Stack }.map { it.first }
                val loose = looks.filter { it.second == null }.map { it.first }
                "§7kill §a" + mine.joinToString(" > ").ifEmpty { "none" } + " §7stack §6" + stack.joinToString().ifEmpty { "none" } +
                    (if (loose.isEmpty()) "" else " §7unassigned §d" + loose.joinToString())
            }
        }
        modMessage("§dBR debug §7$at\n  $role\n  $shows")
    }

    /** With Debug: one log line per room change with each link the boxes need. */
    private fun traceRoom() {
        val cur = ScanUtils.currentRoom
        val name = cur?.let(::nameOf)
        val key = name ?: "none"
        if (key == tracedRoom) return
        tracedRoom = key
        logger.info(
            "[BR Roles] room={} state={} rushing={} rushRoom={} onRush={} placed={} scannedRooms={} path={} boxes={} inRoom={} " +
                "shownRooms={} shown={} drawn={} roles={} active={} late={}",
            name, cur?.data?.state, rushing, rushRoom, onRush(name), name?.let { placed(it) != null }, ScanUtils.scannedRooms.size,
            path.size, boxes.size, boxes.count { it.room == name }, shownRooms().map { it.name }, shown().size, drawn().size,
            roles.describe(late(name)), roles.active, late(name),
        )
    }
}
