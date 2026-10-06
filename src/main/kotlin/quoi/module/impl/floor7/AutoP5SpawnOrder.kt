package quoi.module.impl.floor7

internal class AutoP5SpawnOrder<T> {
    private val pending = mutableListOf<T>()
    val current: T? get() = pending.firstOrNull()

    fun add(dragon: T) {
        if (dragon !in pending) pending.add(dragon)
    }

    fun complete(dragon: T) {
        pending.remove(dragon)
    }

    fun clear() = pending.clear()
}
