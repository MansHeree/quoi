package quoi.module.impl.dungeon.legitroutes

internal object RouteEditing {
    data class Renumbered(val nodes: List<RouteRing>, val names: Map<String, String>)
    fun renumber(nodes: List<RouteRing>, context: String, route: Int): Renumbered {
        val ordered = ordered(nodes.filter { it.context == context && it.routeSlot == route })
        val names = ordered.mapIndexed { index, node -> node.name to "ring_${index + 1}" }.toMap()
        val replacements = ordered.map { node ->
            node.copy(name = names.getValue(node.name), next = node.next?.let { names[it] })
        }
        var index = 0
        val result = nodes.map { if (it.context == context && it.routeSlot == route) replacements[index++] else it }
        return Renumbered(result, names)
    }
    private fun sameRoom(a: RouteRing, b: RouteRing) = a.context == b.context && a.routeSlot == b.routeSlot
    fun ordered(nodes: List<RouteRing>): List<RouteRing> {
        val result = mutableListOf<RouteRing>()
        val children = nodes.filter { candidate ->
            nodes.any { sameRoom(it, candidate) && it.next == candidate.name }
        }.toSet()
        for (root in nodes.filterNot { it in children } + nodes) {
            if (root in result) continue
            result.addAll(sequence(nodes, root).filterNot { it in result })
        }
        return result
    }
    fun miningGroup(nodes: List<RouteRing>, selected: RouteRing): List<RouteRing> {
        if (selected.action != "mine") return emptyList()
        val chain = sequence(nodes, selected)
        val index = chain.indexOf(selected)
        if (index < 0) return emptyList()
        var first = index
        var last = index
        while (first > 0 && chain[first - 1].action == "mine") first--
        while (last + 1 < chain.size && chain[last + 1].action == "mine") last++
        return chain.subList(first, last + 1)
    }
    fun sequence(nodes: List<RouteRing>, selected: RouteRing): List<RouteRing> {
        val room = nodes.filter { sameRoom(it, selected) }
        var head = selected
        val seen = mutableSetOf(head.name)
        while (true) {
            val parent = room.firstOrNull { it.next == head.name } ?: break
            if (!seen.add(parent.name)) break
            head = parent
        }
        val result = mutableListOf<RouteRing>()
        seen.clear()
        var node: RouteRing? = head
        while (node != null && seen.add(node.name)) {
            result.add(node)
            val nextName = node.next
            node = room.firstOrNull { it.name == nextName }
        }
        return result
    }
    fun insertAfter(nodes: List<RouteRing>, selected: RouteRing, added: RouteRing): List<RouteRing> {
        require(sameRoom(selected, added) && added.name != selected.name)
        require(nodes.none { sameRoom(it, added) && it.name == added.name })
        return nodes.map { if (it == selected) it.copy(next = added.name) else it } + added.copy(next = selected.next)
    }
    fun link(nodes: List<RouteRing>, selected: RouteRing, destination: RouteRing?): List<RouteRing> {
        if (destination != null) {
            require(sameRoom(selected, destination) && selected.name != destination.name) {
                "Select a different node in this room route."
            }
            require(
                nodes.none {
                    sameRoom(it, selected) && it.name != selected.name && it.next == destination.name
                }
            ) { "That node already belongs to a sequence." }
            var cursor: RouteRing? = destination
            val seen = mutableSetOf<String>()
            while (cursor != null) {
                require(cursor.name != selected.name && seen.add(cursor.name)) { "Link would create a loop." }
                val nextName = cursor.next
                cursor = nodes.firstOrNull { sameRoom(it, selected) && it.name == nextName }
            }
        }
        return nodes.map { if (it == selected) it.copy(next = destination?.name) else it }
    }
    fun move(nodes: List<RouteRing>, selected: RouteRing, delta: Int): List<RouteRing> {
        val sequence = sequence(nodes, selected)
        if (sequence.size <= 1) {
            val room = nodes.filter { sameRoom(it, selected) }
            val from = room.indexOf(selected)
            val to = from + delta
            if (from < 0 || to !in room.indices) return nodes
            val a = nodes.indexOf(selected)
            val b = nodes.indexOf(room[to])
            return nodes.toMutableList().also {
                it[a] = nodes[b]
                it[b] = selected
            }
        }
        val from = sequence.indexOf(selected)
        val to = from + delta
        if (to !in sequence.indices) return nodes
        val ordered = sequence.toMutableList().apply { add(to, removeAt(from)) }
        val replacements = ordered.mapIndexed { index, node ->
            node.copy(next = ordered.getOrNull(index + 1)?.name)
        }.associateBy { it.name }
        return nodes.map { if (sameRoom(it, selected)) replacements[it.name] ?: it else it }
    }
}
