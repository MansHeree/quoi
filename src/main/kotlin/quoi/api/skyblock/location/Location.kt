package quoi.api.skyblock.location

import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSetObjectivePacket
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket
import quoi.QuoiMod.mc
import quoi.annotations.Init
import quoi.api.events.AreaEvent
import quoi.api.events.PacketEvent
import quoi.api.events.ServerEvent
import quoi.api.events.WorldEvent
import quoi.api.events.core.EventListener
import quoi.api.events.core.Priority
import quoi.api.events.core.on
import quoi.module.impl.render.clickgui.ClickGui
import quoi.utils.StringUtils.noControlCodes
import quoi.utils.StringUtils.startsWithOneOf
import quoi.utils.equalsOneOf

/**
 * modified OdinFabric (BSD 3-Clause)
 * copyright (c) 2025-2026 odtheking
 * original: https://github.com/odtheking/OdinFabric/blob/main/src/main/kotlin/com/odtheking/odin/utils/skyblock/LocationUtils.kt
 */
@Init
object Location : EventListener {
    var onHypixel: Boolean = false
        private set
    var onP3Sim: Boolean = false
        private set
    /**
     * In a local P3 sim: a singleplayer world named p3sim, the F7 boss arena where the boss's lines and the device and
     * terminal messages come as Hypixel sends them. quoi takes it as the F7 boss, like the p3sim server.
     */
    val inLocalP3Sim: Boolean
        get() = mc.singleplayerServer?.worldData?.levelName == "p3sim"
    /**
     * In a P3 Sim world, your own or a party's: island checks take it as SkyBlock's F7 boss, though it's singleplayer.
     * Set by the P3 Sim, which only 26.3's build has.
     */
    var inP3SimWorld: () -> Boolean = { false }
    var onAlpha: Boolean = false
        private set
    var inSkyblock: Boolean = false
        private set
    var currentArea: Island = Island.Unknown
        private set
    var subarea: String? = null
        private set
    var currentServer: String? = null
        private set
    var previousServer: String? = null
        private set

    private val teamRegex = Regex("^team_(\\d+)$")
    private val subAreaRegex = Regex("^ ([\uE067\uE020]) .*")
    private val serverIdRegex = Regex("\\d\\d/\\d\\d/\\d\\d (\\w{0,6}) *")

    init {
        on<PacketEvent.ReceivedPost> {
            when (packet) {
                is ClientboundPlayerInfoUpdatePacket -> {
                    if (!currentArea.isArea(Island.Unknown) || packet.actions()
                            .none { it.equalsOneOf(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME) }
                    ) return@on
                    val area = packet.entries().find {
                        it.displayName?.string?.startsWithOneOf("Area: ", "Dungeon: ") == true
                    }?.displayName?.string ?: return@on
                    val newArea = Island.entries
                        .filter { area.contains(it.displayName, true) }
                        .maxByOrNull { it.displayName.length }
                        ?: Island.Unknown
                    if (newArea !== currentArea) {
                        currentArea = newArea
                        AreaEvent.Main(newArea).post()
                    }
                }

                is ClientboundSetObjectivePacket ->
                    if (!inSkyblock) inSkyblock =
                        (onHypixel && packet.objectiveName == "SBScoreboard") || ClickGui.forceSkyblock || onP3Sim

                is ClientboundSetPlayerTeamPacket -> {
                    val team = packet.parameters.orElse(null) ?: return@on
                    val text = (team.playerPrefix.string + team.playerSuffix.string).noControlCodes

                    if (packet.name.matches(teamRegex) && text.matches(subAreaRegex) && text.lowercase() != subarea) {
                        subarea = text.lowercase()
                        AreaEvent.Sub(text).post()
                    }

                    if (currentArea == Island.Unknown) serverIdRegex.find(text)?.groupValues?.getOrNull(1)?.let {
                        if (currentServer == it) return@let
                        previousServer = currentServer
                        currentServer = it
                    }
                }
            }
        }

        on<WorldEvent.Change>(Priority.LOW) {
            currentArea = Island.Unknown
            inSkyblock = ClickGui.forceSkyblock
            AreaEvent.Main(currentArea).post()

            if (subarea == null) return@on
            AreaEvent.Sub(null).post()
            subarea = null
        }

        on<ServerEvent.Connect> {
            if (mc.hasSingleplayerServer()) {
                currentArea = Island.SinglePlayer
                return@on
            }
            onP3Sim = mc.runCatching { ip.contains("p3sim", true) }.getOrDefault(false)
            onHypixel = mc.runCatching {
                ip.contains("hypixel", true) ||
                    (ClickGui.hypixelProxy.isNotBlank() && ip.equals(ClickGui.hypixelProxy.trim(), true))
            }.getOrDefault(false) || onP3Sim
            onAlpha = mc.runCatching { ip == "alpha.hypixel.net" }.getOrDefault(false)
        }

        on<ServerEvent.Disconnect> {
            currentArea = Island.Unknown
            subarea = null
            currentServer = null
            previousServer = null
            inSkyblock = false
            onHypixel = false
            onP3Sim = false
            onAlpha = false
        }
    }
}
