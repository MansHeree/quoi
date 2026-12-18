package quoi.module.impl.dungeon.legitroutes

internal class RouteEditHistory(private val limit: Int = 100) {
    private val undo = mutableMapOf<String, MutableList<List<RouteRing>>>()
    private val redo = mutableMapOf<String, MutableList<List<RouteRing>>>()
    fun record(room: String, before: List<RouteRing>, after: List<RouteRing>) {
        if (before == after) return
        val past = undo.getOrPut(room) { mutableListOf() }
        past.add(before.toList())
        if (past.size > limit) past.removeAt(0)
        redo.remove(room)
    }
    fun peekUndo(room: String): List<RouteRing>? = undo[room]?.lastOrNull()
    fun peekRedo(room: String): List<RouteRing>? = redo[room]?.lastOrNull()
    fun commitUndo(room: String, current: List<RouteRing>) {
        check(undo[room]?.isNotEmpty() == true)
        redo.getOrPut(room) { mutableListOf() }.add(current.toList())
        undo.getValue(room).removeAt(undo.getValue(room).lastIndex)
    }
    fun commitRedo(room: String, current: List<RouteRing>) {
        check(redo[room]?.isNotEmpty() == true)
        undo.getOrPut(room) { mutableListOf() }.add(current.toList())
        redo.getValue(room).removeAt(redo.getValue(room).lastIndex)
    }
}
