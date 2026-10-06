package quoi.module.impl.floor7

internal class AutoP5SpawnOrder<T> {
    private val pending = mutableListOf<T>()
    private var openingSeen = false
    private var skippedOpening: T? = null
    val current: T? get() = pending.firstOrNull()

    fun add(dragon: T, skipFirstOpening: Boolean = false) {
        if (!openingSeen) {
            openingSeen = true
            if (skipFirstOpening) {
                skippedOpening = dragon
                return
            }
        }
        if (dragon == skippedOpening) return
        skippedOpening = null
        if (dragon !in pending) pending.add(dragon)
    }

    fun complete(dragon: T) {
        pending.remove(dragon)
    }

    fun clear() {
        pending.clear()
        openingSeen = false
        skippedOpening = null
    }
}
