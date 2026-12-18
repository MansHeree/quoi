package quoi.module.impl.dungeon

import quoi.annotations.AlwaysActive
import quoi.module.impl.dungeon.recorder.MovementRecorder

@AlwaysActive
object BossRecorder : MovementRecorder(
    "Boss Recorder",
    "Record and replay your own F7/M7 boss movement with /bossroute.",
    rooms = false,
    commandName = "bossroute",
    alias = "br",
    folderName = "boss_recordings",
    ringsName = "boss_recording_rings.json",
)
