package quoi.config

import com.google.gson.*
import quoi.QuoiMod.logger
import quoi.QuoiMod.mc
import quoi.api.events.GameEvent
import quoi.api.events.core.EventListener
import quoi.api.events.core.once
import quoi.module.ModuleManager
import quoi.module.settings.Saving
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * This class handles loading and saving Modules and their settings.
 *
 * @author Stivais
 */
object Config : EventListener {

    private val gson = GsonBuilder().setPrettyPrinting().create()
    private var loaded = false

    private val configFile = File(mc.gameDirectory, "config/quoi!/quoi-config.json").apply {
        try {
            parentFile?.mkdirs()
            createNewFile()
        } catch (e: Exception) {
            println("Error initializing module config\n${e.message}")
            logger.error("Error initializing module config", e)
        }
    }

    init {
        once<GameEvent.Unload> { save() }
    }

    private val backupFile get() = File(configFile.parentFile, "${configFile.name}.bak")

    /** The saved modules, or null if [file] is missing, empty or unreadable (e.g. cut off by a crash mid-save). */
    private fun readModules(file: File): JsonArray? = runCatching {
        if (!file.isFile) return null
        val text = file.bufferedReader().use { it.readText() }
        if (text.isBlank()) return null
        JsonParser.parseString(text).takeIf { it.isJsonArray }?.asJsonArray?.takeIf { it.size() > 0 }
    }.getOrNull()

    fun load() {
        loaded = false
        try {
            val main = readModules(configFile)
            val modulesArray = main ?: readModules(backupFile)?.also {
                logger.warn("quoi-config.json was empty or broken; restored settings from ${backupFile.name}")
            }
            if (modulesArray == null) {
                // first launch, or both files unreadable: keep a copy of the broken one, then start from defaults
                if (configFile.length() > 0L) {
                    val broken = File(configFile.parentFile, "${configFile.name}.broken-${System.currentTimeMillis()}")
                    runCatching { Files.copy(configFile.toPath(), broken.toPath()) }
                    logger.error("quoi-config.json and its backup are unreadable; kept a copy as ${broken.name}")
                }
                loaded = true
                return
            }
            run {
                for (modules in modulesArray) {
                    val moduleObj = modules?.asJsonObject ?: continue
                    val module = ModuleManager.getModuleByName(moduleObj.get("name").asString) ?: continue
                    if (moduleObj.get("enabled").asBoolean != module.enabled) module.toggle()
                    val settingsElement = moduleObj.get("settings") ?: continue

                    when {
                        settingsElement.isJsonArray -> {
                            for (j in settingsElement.asJsonArray) {
                                val settingObj = j?.asJsonObject?.entrySet() ?: continue
                                val setting = module.getSettingByName(settingObj.firstOrNull()?.key) ?: continue
                                if (setting is Saving) setting.read(settingObj.first().value)
                            }
                        }

                        settingsElement.isJsonObject -> {
                            val settingObj = settingsElement.asJsonObject.entrySet()
                            for ((key, value) in settingObj) {
                                val setting = module.getSettingByName(key) ?: continue
                                if (setting is Saving) setting.read(value)
                            }
                        }
                    }
                }
                loaded = true
            }
        } catch (e: Exception) {
            println("Error loading config.\n${e.message}")
            logger.error("Error initializing module config", e)
        }
    }

    fun save() {
        if (!loaded) return
        try {
            // reason doing this is better is that
            // using like a custom serializer leaves 'null' in settings that don't save
            // code looks hideous tho, but it fully works
            val jsonArray = JsonArray().apply {
                for (module in ModuleManager.modules) {
                    add(JsonObject().apply {
                        add("name", JsonPrimitive(module.name))
                        add("enabled", JsonPrimitive(module.enabled))
                        add("settings", JsonObject().apply {
                            for (setting in module.settings) {
                                if (setting is Saving) add(setting.jsonName, setting.write())
                            }
                        })
                    })
                }
            }
            // Write a temp file and swap it in, so a crash mid-save can't leave an empty or half-written config;
            // the previous good config is kept as a backup.
            val tmpFile = File(configFile.parentFile, "${configFile.name}.tmp")
            tmpFile.bufferedWriter().use { it.write(gson.toJson(jsonArray)) }
            if (readModules(configFile) != null) Files.copy(configFile.toPath(), backupFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            Files.move(tmpFile.toPath(), configFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (e: Exception) {
            println("Error saving config.\n${e.message}")
            logger.error("Error saving config.", e)
        }
    }
}