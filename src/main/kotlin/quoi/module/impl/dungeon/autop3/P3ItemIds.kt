package quoi.module.impl.dungeon.autop3

internal object P3ItemIds {
    fun alternatives(item: String): Array<String> = when (item.uppercase()) {
        "BONZO_STAFF", "STARRED_BONZO_STAFF" -> arrayOf(
            item,
            if (item.equals("BONZO_STAFF", true)) "STARRED_BONZO_STAFF" else "BONZO_STAFF"
        )
        else -> arrayOf(item)
    }
}
