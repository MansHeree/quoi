package quoi.module.impl.dungeon.recorder

/**
 * What a recording does at a moment, read back out of its frames: etherwarps, clicks, item uses, swaps, jumps,
 * secrets and the boss markers. [physical] actions move you (teleports, jumps), so deleting or moving one would
 * leave the rest of the route somewhere else; those are fixed by re-recording from before them instead.
 */
enum class ActionKind(
    val label: String,
    val colour: Int,
    val marker: Int = colour,
    val labelled: Boolean = true,
    val physical: Boolean = false
) {
    ETHERWARP("E", 0xFFB46CF5.toInt(), physical = true),
    AOTV("AOTV", 0xFFD08CFF.toInt(), physical = true),
    TELEPORT("TP", 0xFFF07CC8.toInt(), physical = true),
    PEARL("Pearl", 0xFF3FC9A8.toInt(), physical = true),
    BONZO("Bonzo", 0xFFE0607E.toInt(), physical = true),
    SUPERBOOM("Superboom", 0xFFF5923E.toInt()),
    SECRET("Secret", 0xFF5AAEF5.toInt(), 0xFFF2CC3D.toInt()),
    BAT("Bat", 0xFF6FD66F.toInt(), 0xFFF2CC3D.toInt()),
    ITEM("Item", 0xFFF2CC3D.toInt()),
    INTERACT("Interact", 0xFF7FB8FF.toInt()),
    USE("Use", 0xFF9AD0FF.toInt()),
    CLICK("Click", 0xFFE8E8E8.toInt()),
    MINE("Mine", 0xFFC8A060.toInt(), labelled = false),
    SWAP("Swap", 0xFF8C8C8C.toInt(), labelled = false),
    JUMP("Jump", 0xFF6F7F8F.toInt(), labelled = false, physical = true),
    TERMINAL("Terminal", 0xFF66D9D9.toInt()),
    LEAP("Leap", 0xFF66D9D9.toInt()),
    LOADOUT("Loadout", 0xFF66D9D9.toInt()),
}

/** One action: it starts at [tick] and its input is held until [end]. [name] overrides the kind's label (e.g. "Spirit"). */
data class RouteAction(
    val kind: ActionKind,
    val tick: Int,
    val end: Int = tick,
    val name: String = kind.label,
    val detail: String = "",
    val input: Input = Input.NONE,
    val secret: BossSecret? = null,
    val moves: Boolean = kind.physical,
) {
    enum class Input { NONE, USE, ATTACK }
    val colour get() = kind.colour
    val marker get() = kind.marker

    /** Shown over the timeline; minor actions (mining, swaps, jumps) are only ticks there, and listed in full. */
    val label get() = if (kind.labelled) name else ""
}

/** What can be added at the cursor from the editor. */
enum class AddKind(val label: String) {
    INTERACT("Right click"),
    CLICK("Left click"),
    SECRET("Secret mark"),
    BAT("Bat mark"),
    ITEM("Item mark"),
    SLOT1("Swap to 1"),
    SLOT2("Swap to 2"),
    SLOT3("Swap to 3"),
    SLOT4("Swap to 4"),
    SLOT5("Swap to 5"),
    SLOT6("Swap to 6"),
    SLOT7("Swap to 7"),
    SLOT8("Swap to 8"),
    SLOT9("Swap to 9"),
}

/** Reading and editing recordings, keeping every tick-based list (camera, markers, secrets) lined up with the frames. */
internal object RecordingEdits {
    private val warpItems = setOf("ASPECT_OF_THE_VOID", "ASPECT_OF_THE_END")
    private val boomItems = setOf("SUPERBOOM_TNT", "INFINITE_SUPERBOOM_TNT")
    private val itemNames = mapOf(
        "SPIRIT_SCEPTRE" to "Spirit", "HYPERION" to "Hype", "ASTRAEA" to "Hype", "SCYLLA" to "Hype",
        "VALKYRIE" to "Hype",
        "JERRY_STAFF" to "Jerry", "GYROKINETIC_WAND" to "Gyro", "ICE_SPRAY_WAND" to "Ice spray", "TERMINATOR" to "Shot",
        "DUNGEONBREAKER" to "Breaker", "INFINITE_SPIRIT_LEAP" to "Leap", "SPIRIT_LEAP" to "Leap",
    )

    private fun mining(item: String?) = item == "DUNGEONBREAKER" || item?.contains("pickaxe", ignoreCase = true) == true
    fun itemName(item: String?) = when {
        item == null -> "empty hand"
        item.startsWith("minecraft:") -> item.removePrefix("minecraft:").replace('_', ' ')
        else -> item.lowercase().split('_').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
    }

    /** Runs of a held input: first and last tick of each. */
    private fun runs(frames: List<BossFrame>, held: (BossFrame) -> Boolean): List<IntRange> {
        val out = mutableListOf<IntRange>()
        var i = 0
        while (i < frames.size) {
            if (!held(frames[i])) {
                i++
                continue
            }
            val start = i
            while (i < frames.size && held(frames[i])) i++
            out += start until i
        }
        return out
    }

    fun actions(route: BossRecording): List<RouteAction> {
        val f = route.frames
        val out = mutableListOf<RouteAction>()
        for (r in runs(f) { it.use }) {
            val first = f[r.first]
            val item = first.item
            fun use(kind: ActionKind, name: String = kind.label) =
                RouteAction(kind, r.first, r.last, name, itemName(item), RouteAction.Input.USE)
            out += when {
                item in warpItems && first.sneak -> use(ActionKind.ETHERWARP)
                item in warpItems -> use(ActionKind.AOTV)
                item in boomItems -> use(ActionKind.SUPERBOOM)
                item == "ENDER_PEARL" || item == "minecraft:ender_pearl" -> use(ActionKind.PEARL)
                item?.contains("BONZO_STAFF") == true -> use(ActionKind.BONZO)
                item in itemNames -> use(ActionKind.USE, itemNames.getValue(item!!))
                else -> use(ActionKind.INTERACT)
            }
        }
        for (r in runs(f) { it.attack }) {
            val item = f[r.first].item
            val kind = when {
                item in boomItems -> ActionKind.SUPERBOOM
                mining(item) -> ActionKind.MINE
                else -> ActionKind.CLICK
            }
            out += RouteAction(kind, r.first, r.last, detail = itemName(item), input = RouteAction.Input.ATTACK)
        }
        for (i in 1 until f.size) {
            if (f[i].slot !=
                f[i - 1].slot
            ) out +=
                RouteAction(ActionKind.SWAP, i, detail = "slot ${f[i].slot + 1}: ${itemName(f[i].item)}")
            if (f[i].jump && !f[i - 1].jump) out += RouteAction(ActionKind.JUMP, i)
        }
        if (f.firstOrNull()?.jump == true) out += RouteAction(ActionKind.JUMP, 0)
        // A warp or pearl only moves you if the recording lands somewhere just after; one that didn't (or was added
        // in the editor) is an ordinary click that can be deleted or moved.
        val teleports = BossReplayChecks.teleportTicks(f)
        for (i in out.indices) {
            val a = out[i]
            if (a.kind in setOf(ActionKind.ETHERWARP, ActionKind.AOTV, ActionKind.PEARL) &&
                teleports.none { it - a.tick in 0..10 }
            )
                out[i] = a.copy(moves = false, detail = "${a.detail}, no teleport")
        }
        // A landing nothing explains (no warp, pearl or Bonzo just before) is shown on its own.
        val movers = out.filter { it.moves && it.kind != ActionKind.JUMP }
        teleports.forEach { t ->
            if (movers.none { t - it.tick in 0..8 }) {
                val moved = BossReplayChecks.distance(f[t], f[t - 1].x, f[t - 1].y, f[t - 1].z)
                out +=
                    RouteAction(
                        ActionKind.TELEPORT,
                        t,
                        detail = String.format(java.util.Locale.ROOT, "moved %.1f blocks", moved)
                    )
            }
        }
        // A chest/lever secret right after a right click is that click: one action, not two.
        route.secrets.orEmpty().forEach { s ->
            val kind = when (s.type) {
                "bat" -> ActionKind.BAT
                "item" -> ActionKind.ITEM
                else -> ActionKind.SECRET
            }
            val click = out.indexOfLast { it.kind == ActionKind.INTERACT && s.tick - it.tick in 0..6 }
            if (kind == ActionKind.SECRET &&
                click >= 0
            ) out[click] = out[click].copy(kind = ActionKind.SECRET, name = "Secret", secret = s)
            else out += RouteAction(kind, s.tick, detail = "collected", secret = s)
        }
        route.terminalWaits.orEmpty().forEach {
            out +=
                RouteAction(ActionKind.TERMINAL, it, detail = "waits for the terminal")
        }
        route.leaps.orEmpty().forEach {
            out +=
                RouteAction(ActionKind.LEAP, it.tick, name = "Leap ${it.role}", detail = "leap to ${it.role}")
        }
        route.loadoutSwaps.orEmpty().forEach { out += RouteAction(ActionKind.LOADOUT, it, detail = "loadout swap") }
        return out.sortedWith(compareBy({ it.tick }, { it.kind.ordinal }))
    }

    private fun setInput(frames: MutableList<BossFrame>, range: IntRange, input: RouteAction.Input, on: Boolean) {
        for (i in range) {
            frames[i] = when (input) {
                RouteAction.Input.USE -> frames[i].copy(use = on)
                RouteAction.Input.ATTACK -> frames[i].copy(attack = on)
                RouteAction.Input.NONE -> frames[i]
            }
        }
    }

    private fun fail(message: String) = Result.failure<BossRecording>(IllegalStateException(message))

    /** Removes one action. Fails with a reason for actions that move you, since everything after would be off. */
    fun delete(route: BossRecording, a: RouteAction): Result<BossRecording> {
        if (a.moves) return fail(
            "${a.name} moves you, so the rest of the route would be off. Use Re-record here just before it."
        )
        val frames = route.frames.toMutableList()
        return Result.success(
            when (a.kind) {
                ActionKind.TERMINAL -> route.copy(terminalWaits = route.terminalWaits?.minus(a.tick))
                ActionKind.LEAP -> route.copy(leaps = route.leaps?.filterNot { it.tick == a.tick })
                ActionKind.LOADOUT -> {
                    val i = route.loadoutSwaps.orEmpty().indexOf(a.tick)
                    route.copy(
                        loadoutSwaps = route.loadoutSwaps?.filterIndexed { j, _ ->
                            j != i
                        },
                        loadoutCommands = route.loadoutCommands?.filterIndexed { j, _ ->
                            j !=
                                i
                        }
                    )
                }
                ActionKind.SWAP -> {
                    // Stay on the previous slot until the next swap.
                    val before = frames[a.tick - 1]
                    val slot = frames[a.tick].slot
                    var i = a.tick
                    while (i < frames.size &&
                        frames[i].slot == slot
                    ) {
                        frames[i] = frames[i].copy(slot = before.slot, item = before.item)
                        i++
                    }
                    route.copy(frames = frames)
                }
                else -> {
                    setInput(frames, a.tick..a.end, a.input, false)
                    route.copy(frames = frames, secrets = a.secret?.let { route.secrets?.minus(it) } ?: route.secrets)
                }
            }
        )
    }

    /** Moves one action [delta] ticks; its input and its secret go with it. */
    fun move(route: BossRecording, a: RouteAction, delta: Int): Result<BossRecording> {
        if (a.moves) return fail("${a.name} moves you; it can't be shifted without breaking the route.")
        if (a.tick + delta < (if (a.kind == ActionKind.SWAP) 1 else 0) ||
            a.end + delta > route.frames.lastIndex
        ) return fail("Can't move past the ends of the route.")
        val frames = route.frames.toMutableList()
        fun shiftMark(t: Int) = if (t == a.tick) t + delta else t
        val secrets =
            a.secret?.let { s ->
                route.secrets?.map {
                    if (it ==
                        s
                    ) it.copy(tick = (it.tick + delta).coerceIn(0, route.frames.size)) else it
                }
            }
                ?: route.secrets
        return Result.success(
            when (a.kind) {
                ActionKind.TERMINAL -> route.copy(terminalWaits = route.terminalWaits?.map(::shiftMark))
                ActionKind.LEAP -> route.copy(
                    leaps = route.leaps?.map {
                        if (it.tick ==
                            a.tick
                        ) it.copy(tick = it.tick + delta) else it
                    }
                )
                ActionKind.LOADOUT -> route.copy(loadoutSwaps = route.loadoutSwaps?.map(::shiftMark))
                ActionKind.SWAP -> {
                    val before = frames[a.tick - 1]
                    val after = frames[a.tick]
                    if (delta <
                        0
                    ) for (i in (a.tick + delta) until a.tick) {
                        frames[i] =
                            frames[i].copy(slot = after.slot, item = after.item)
                    }
                    else for (i in a.tick until a.tick + delta) {
                        frames[i] =
                            frames[i].copy(slot = before.slot, item = before.item)
                    }
                    route.copy(frames = frames)
                }
                else -> {
                    setInput(frames, a.tick..a.end, a.input, false)
                    setInput(frames, (a.tick + delta)..(a.end + delta), a.input, true)
                    route.copy(frames = frames, secrets = secrets)
                }
            }
        )
    }

    /** Adds an action at [tick]. A click lasts one tick, with whatever was held then. */
    fun add(route: BossRecording, tick: Int, kind: AddKind): Result<BossRecording> {
        val frames = route.frames.toMutableList()
        val f = frames[tick]
        fun mark(type: String) = Result.success(
            route.copy(
                secrets = (route.secrets.orEmpty() + BossSecret(tick, type)).sortedBy {
                    it.tick
                }
            )
        )
        return when (kind) {
            AddKind.INTERACT -> if (f.use) fail("Already right-clicking here.") else {
                frames[tick] = f.copy(use = true)
                Result.success(route.copy(frames = frames))
            }
            AddKind.CLICK -> if (f.attack) fail("Already left-clicking here.") else {
                frames[tick] = f.copy(attack = true)
                Result.success(route.copy(frames = frames))
            }
            AddKind.SECRET -> mark("chest")
            AddKind.BAT -> mark("bat")
            AddKind.ITEM -> mark("item")
            else -> {
                val slot = kind.ordinal - AddKind.SLOT1.ordinal
                if (f.slot == slot) return fail("Already holding slot ${slot + 1} here.")
                // The item in that slot is whatever the recording held there elsewhere.
                val item = frames.firstOrNull { it.slot == slot }?.item
                val from = f.slot
                var i = tick
                while (i < frames.size &&
                    frames[i].slot == from
                ) {
                    frames[i] = frames[i].copy(slot = slot, item = item)
                    i++
                }
                Result.success(route.copy(frames = frames))
            }
        }
    }

    /** Removes ticks [from, until). Camera samples and markers inside go, later ones move back with the frames. */
    fun cut(route: BossRecording, from: Int, until: Int): BossRecording {
        val a = from.coerceIn(0, route.frames.size)
        val b = until.coerceIn(a, route.frames.size)
        if (a == b) return route
        val gap = b - a
        fun shift(t: Int): Int? = when {
            t < a -> t
            t < b -> null
            else -> t - gap
        }
        val keptSwaps = route.loadoutSwaps.orEmpty().withIndex().mapNotNull { (i, t) ->
            shift(t)?.let {
                it to
                    route.loadoutCommands?.getOrNull(i)
            }
        }
        return route.copy(
            frames = route.frames.subList(0, a) + route.frames.subList(b, route.frames.size),
            camera = route.camera?.mapNotNull { s ->
                when {
                    s.tick < a -> s
                    s.tick < b -> null
                    else -> s.copy(
                        tick =
                        s.tick - gap
                    )
                }
            },
            terminalWaits = route.terminalWaits?.mapNotNull(::shift),
            leaps = route.leaps?.mapNotNull { l -> shift(l.tick)?.let { l.copy(tick = it) } },
            loadoutSwaps = route.loadoutSwaps?.let { keptSwaps.map { it.first } },
            loadoutCommands = route.loadoutCommands?.let { keptSwaps.map { it.second } },
            knockbacks = route.knockbacks?.mapNotNull(::shift),
            secrets = route.secrets?.mapNotNull { s -> shift(s.tick)?.let { s.copy(tick = it) } },
        )
    }

    /** Keeps ticks [from, to] only. */
    fun trim(route: BossRecording, from: Int, to: Int): BossRecording =
        cut(cut(route, to + 1, route.frames.size), 0, from)

    /** How far a cut of [from, until) would make playback jump; only safe where you were standing still. */
    fun cutJump(route: BossRecording, from: Int, until: Int): Double {
        val before = route.frames.getOrNull(from - 1) ?: return 0.0
        val after = route.frames.getOrNull(until) ?: return 0.0
        return BossReplayChecks.distance(after, before.x, before.y, before.z)
    }

    /** Deletes [from, to]: the start or end is trimmed off; a middle part only where you came back to the same spot. */
    fun deleteRange(route: BossRecording, from: Int, to: Int): Result<BossRecording> {
        if (from <= 0 && to >= route.frames.lastIndex) return fail("That's the whole route.")
        if (from <= 0) return Result.success(cut(route, 0, to + 1))
        if (to >= route.frames.lastIndex) return Result.success(cut(route, from, route.frames.size))
        val jump = cutJump(route, from, to + 1)
        if (jump > 0.3) return fail(
            String.format(
                java.util.Locale.ROOT,
                "You moved %.1f blocks in that part, so playback would jump. Use Re-record here at its start instead.",
                jump
            )
        )
        return Result.success(cut(route, from, to + 1))
    }

    /**
     * Standing-still time: runs of at least [minRun] ticks where you didn't move, look around, press anything or
     * switch items, and nothing was marked. Each run is shortened to [keep] ticks. Returns the route and ticks removed.
     */
    fun removeIdle(route: BossRecording, minRun: Int = 10, keep: Int = 2): Pair<BossRecording, Int> {
        val f = route.frames
        val marked = (
            route.terminalWaits.orEmpty() + route.leaps.orEmpty().map { it.tick } +
                route.loadoutSwaps.orEmpty() +
                route.knockbacks.orEmpty() + route.secrets.orEmpty().map { it.tick }
            ).toSet()
        fun idle(i: Int): Boolean {
            if (i == 0 || i in marked) return false
            val a = f[i - 1]
            val b = f[i]
            return BossReplayChecks.distance(
                b,
                a.x,
                a.y,
                a.z
            ) < 1e-4 && BossReplayChecks.yawError(a.yaw, b.yaw) < 0.01f &&
                kotlin.math.abs(a.pitch - b.pitch) < 0.01f && !b.forward && !b.backward && !b.left && !b.right &&
                !b.jump &&
                !b.use && !b.attack && a.slot == b.slot && a.sneak == b.sneak
        }
        val runs = mutableListOf<IntRange>()
        var i = 1
        while (i < f.size) {
            if (!idle(i)) {
                i++
                continue
            }
            val start = i
            while (i < f.size && idle(i)) i++
            if (i - start >= minRun) runs += (start + keep) until i
        }
        var result = route
        runs.asReversed().forEach { result = cut(result, it.first, it.last + 1) }
        return result to runs.sumOf { it.last - it.first + 1 }
    }
}
