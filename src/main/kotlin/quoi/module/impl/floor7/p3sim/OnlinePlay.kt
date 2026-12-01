package quoi.module.impl.floor7.p3sim

/**
 * Playing the sim with others over the internet (a party code, or a lobby server) isn't part of quoi's sim: it ran through
 * someone else's servers, with your account checked there. These stand in for it, so the menu's buttons just say so; the
 * sim alone, with its four bots, is all here.
 */
object P3Party {
    val hosting: Boolean get() = false
    val joined: Boolean get() = false
    val code: String? get() = null
    fun players(): List<String> = emptyList()
    fun host() = SimCore.msg("§7Online parties aren't part of quoi's P3 sim.")
    fun join(code: String, asVersion: String = "") = SimCore.msg("§7Online parties aren't part of quoi's P3 sim.")
    fun stopHosting(unpublish: Boolean = true) {}
}

object AdsServer {
    @JvmStatic val active: Boolean get() = false
    val listed: Boolean get() = false
    val inHostsSim: Boolean get() = false
    fun start() = SimCore.msg("§7Hosting on a lobby server isn't part of quoi's P3 sim.")
    fun stop(unpublish: Boolean = true) {}
    fun register() {}
}
