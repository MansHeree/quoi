package quoi.module.impl.dungeon

import quoi.annotations.AlwaysActive
import quoi.module.impl.dungeon.recorder.MovementRecorder

/** Record yourself doing a dungeon room; the recording plays in every copy of that room, whatever its position or rotation. */
@AlwaysActive
object RoomRecorder : MovementRecorder(
    "Room Recorder",
    "Record yourself doing a dungeon room and replay it in any copy of that room with /roomroute.",
    rooms = true,
    commandName = "roomroute",
    alias = "rr",
    folderName = "room_recordings",
    ringsName = "room_recording_rings.json",
)
