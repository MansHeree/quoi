package quoi.module.impl.dungeon.recorder

/** A moment worth marking on a recording's timeline: [colour] for its label, [marker] for its tick on the bar. */
data class TimelineEvent(val tick: Int, val label: String, val colour: Int, val marker: Int = colour)

/**
 * Reading and editing recordings as a timeline: the events to mark, and cuts that keep every tick-based list
 * (camera, terminal waits, leaps, loadout swaps, knockbacks, secrets) lined up with the frames.
 */
internal object RecordingEdits {
    const val ETHERWARP = 0xFFB46CF5.toInt()
    const val TELEPORT = 0xFFF07CC8.toInt()
    const val BOOM = 0xFFF5923E.toInt()
    const val SECRET = 0xFF5AAEF5.toInt()
    const val BAT = 0xFF6FD66F.toInt()
    const val ITEM = 0xFFF2CC3D.toInt()
    // every secret's tick is yellow on the bar; the label says which kind
    const val SECRET_MARK = 0xFFF2CC3D.toInt()
    const val MINE = 0xFFC8A060.toInt()
    const val MARK = 0xFF66D9D9.toInt()

    private val warpItems = setOf("ASPECT_OF_THE_VOID", "ASPECT_OF_THE_END")
    private val boomItems = setOf("SUPERBOOM_TNT", "INFINITE_SUPERBOOM_TNT")

    fun events(route: BossRecording): List<TimelineEvent> {
        val f = route.frames
        val out = mutableListOf<TimelineEvent>()
        BossReplayChecks.teleportTicks(f).forEach { t ->
            val etherwarp = f[t - 1].sneak && f[t - 1].item in warpItems
            out += TimelineEvent(t, if (etherwarp) "E" else "TP", if (etherwarp) ETHERWARP else TELEPORT)
        }
        for (i in f.indices) {
            val prev = f.getOrNull(i - 1)
            if (f[i].use && prev?.use != true && f[i].item in boomItems) out += TimelineEvent(i, "Superboom", BOOM)
            val mining = f[i].attack && (f[i].item == "DUNGEONBREAKER" || f[i].item?.contains("pickaxe", ignoreCase = true) == true)
            if (mining && prev?.attack != true) out += TimelineEvent(i, "", MINE)
        }
        route.secrets.orEmpty().forEach {
            out += when (it.type) {
                "bat" -> TimelineEvent(it.tick, "Bat", BAT, SECRET_MARK)
                "item" -> TimelineEvent(it.tick, "Item", ITEM, SECRET_MARK)
                else -> TimelineEvent(it.tick, "Secret", SECRET, SECRET_MARK)
            }
        }
        route.terminalWaits.orEmpty().forEach { out += TimelineEvent(it, "Terminal", MARK) }
        route.leaps.orEmpty().forEach { out += TimelineEvent(it.tick, "Leap ${it.role}", MARK) }
        route.loadoutSwaps.orEmpty().forEach { out += TimelineEvent(it, "Loadout", MARK) }
        return out.sortedBy { it.tick }
    }

    /** Removes ticks [from, until). Camera samples and markers inside go, later ones move back with the frames. */
    fun cut(route: BossRecording, from: Int, until: Int): BossRecording {
        val a = from.coerceIn(0, route.frames.size)
        val b = until.coerceIn(a, route.frames.size)
        if (a == b) return route
        val gap = b - a
        fun shift(t: Int): Int? = when { t < a -> t; t < b -> null; else -> t - gap }
        val keptSwaps = route.loadoutSwaps.orEmpty().withIndex().mapNotNull { (i, t) -> shift(t)?.let { it to route.loadoutCommands?.getOrNull(i) } }
        return route.copy(
            frames = route.frames.subList(0, a) + route.frames.subList(b, route.frames.size),
            camera = route.camera?.mapNotNull { s -> when { s.tick < a -> s; s.tick < b -> null; else -> s.copy(tick = s.tick - gap) } },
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

    /**
     * Standing-still time: runs of at least [minRun] ticks where you didn't move, look around, press anything or
     * switch items, and nothing was marked. Each run is shortened to [keep] ticks. Returns the route and ticks removed.
     */
    fun removeIdle(route: BossRecording, minRun: Int = 10, keep: Int = 2): Pair<BossRecording, Int> {
        val f = route.frames
        val marked = (route.terminalWaits.orEmpty() + route.leaps.orEmpty().map { it.tick } + route.loadoutSwaps.orEmpty() +
            route.knockbacks.orEmpty() + route.secrets.orEmpty().map { it.tick }).toSet()
        fun idle(i: Int): Boolean {
            if (i == 0 || i in marked) return false
            val a = f[i - 1]; val b = f[i]
            return BossReplayChecks.distance(b, a.x, a.y, a.z) < 1e-4 && BossReplayChecks.yawError(a.yaw, b.yaw) < 0.01f &&
                kotlin.math.abs(a.pitch - b.pitch) < 0.01f && !b.forward && !b.backward && !b.left && !b.right && !b.jump &&
                !b.use && !b.attack && a.slot == b.slot && a.sneak == b.sneak
        }
        val runs = mutableListOf<IntRange>()
        var i = 1
        while (i < f.size) {
            if (!idle(i)) { i++; continue }
            val start = i
            while (i < f.size && idle(i)) i++
            if (i - start >= minRun) runs += (start + keep) until i
        }
        var result = route
        runs.asReversed().forEach { result = cut(result, it.first, it.last + 1) }
        return result to runs.sumOf { it.last - it.first + 1 }
    }
}
