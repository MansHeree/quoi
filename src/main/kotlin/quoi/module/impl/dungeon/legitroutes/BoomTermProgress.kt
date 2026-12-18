package quoi.module.impl.dungeon.legitroutes

internal class BoomTermProgress {
    var attempted = false
        private set
    var targetId: Int? = null
        private set
    var complete = false
        private set
    fun attempt() {
        attempted = true
    }
    fun acquire(id: Int) {
        if (attempted && targetId == null) targetId = id
    }
    fun observe(id: Int, dead: Boolean) {
        acquire(id)
        if (dead) death(id)
    }
    fun death(id: Int) {
        if (attempted && targetId == id) complete = true
    }
    fun princeDeath() {
        if (attempted) complete = true
    }
}
