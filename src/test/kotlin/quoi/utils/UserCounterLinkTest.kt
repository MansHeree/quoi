package quoi.utils

import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

class UserCounterLinkTest {
    private val dir = createTempDirectory("user-counter").toFile()
    private fun link(file: String) = UserCounterLink("quoi", dir.resolve(file), { "Tester" }, { null })

    @Test fun findsTheAddressAndSkipsComments() {
        assertEquals(
            "https://mod-users.example.dev",
            UserCounterLink.addressIn("# where the mods connect\n\n  https://mod-users.example.dev/  \n")
        )
        assertNull(UserCounterLink.addressIn("# not set up yet\n"))
        assertNull(link("a").counts()) // no address: nothing to ask
    }

    @Test fun keepsItsIdAndReplacesABrokenOne() {
        val id = link("id").id()
        assertEquals(id, link("id").id())
        dir.resolve("broken").writeText("not an id")
        val fixed = link("broken").id()
        assertEquals(fixed, dir.resolve("broken").readText())
        assertNotEquals(id, fixed)
    }
}
