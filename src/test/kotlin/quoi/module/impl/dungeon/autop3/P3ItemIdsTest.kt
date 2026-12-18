package quoi.module.impl.dungeon.autop3

import kotlin.test.*

class P3ItemIdsTest {
    @Test fun bonzoAcceptsBothVariantsButPreservesRequestedPreference() {
        assertContentEquals(arrayOf("BONZO_STAFF", "STARRED_BONZO_STAFF"), P3ItemIds.alternatives("BONZO_STAFF"))
        assertContentEquals(
            arrayOf("STARRED_BONZO_STAFF", "BONZO_STAFF"),
            P3ItemIds.alternatives("STARRED_BONZO_STAFF")
        )
        assertContentEquals(arrayOf("ASPECT_OF_THE_VOID"), P3ItemIds.alternatives("ASPECT_OF_THE_VOID"))
    }
}
