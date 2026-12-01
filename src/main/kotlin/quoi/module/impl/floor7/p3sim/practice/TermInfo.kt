package quoi.module.impl.floor7.p3sim.practice

/** The sim tells a terminal-info HUD when sections start and end; quoi's sim has none, so these do nothing. */
object TermInfo {
    fun simStart(section: Int) {}
    fun simClearTime() {}
    fun simSectionTime(section: Int) {}
}
