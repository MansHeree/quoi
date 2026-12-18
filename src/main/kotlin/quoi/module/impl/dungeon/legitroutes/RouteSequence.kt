package quoi.module.impl.dungeon.legitroutes

internal object RouteSequence {
    fun remove(nodes: List<RouteRing>, target: RouteRing): List<RouteRing> = nodes.filterNot { it == target }.map {
        if (it.context == target.context && it.routeSlot == target.routeSlot &&
            it.next == target.name
        ) it.copy(next = target.next) else it
    }
    fun next(
        previous: RouteRing,
        candidates: List<RouteRing>,
        pending: Set<String>,
        x: Double,
        y: Double,
        z: Double
    ): RouteRing? {
        val room = candidates.filter {
            it.context == previous.context && it.routeSlot == previous.routeSlot &&
                it.name != previous.name
        }
        if (previous.next != null) return room.firstOrNull { it.name == previous.next }
        val children = candidates.mapNotNull { it.next }.toSet()
        return room.firstOrNull { it.name !in children && it.name in pending && it.contains(x, y, z) }
    }

    fun digDown(
        names: List<String>,
        context: String,
        route: Int,
        x: Double,
        firstBlockY: Int,
        z: Double,
        yaw: Float,
        radius: Double
    ): List<RouteRing> {
        require(names.size == 3 && names.toSet().size == 3)
        return names.mapIndexed { index, name ->
            RouteRing(
                name, context, if (index < 2) "mine" else "etherwarp", x, firstBlockY + 1.0, z, yaw, 90f, radius,
                tx = x, ty = firstBlockY - index + 0.5, tz = z, route = route, crouch = true,
                next = names.getOrNull(index + 1), etherwarpDown = index == 2
            )
        }
    }
}
