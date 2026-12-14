package com.aistudio.atlas.data.settings

import com.aistudio.atlas.domain.model.AppSettings
import com.aistudio.atlas.domain.repository.SettingsRepository
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

object AppJson {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }
}

class FileSettingsRepository(
    private val file: File
) : SettingsRepository {
    @Volatile
    private var cache: AppSettings? = null

    @Synchronized
    override fun load(): AppSettings {
        cache?.let { return it }
        val loaded = try {
            if (file.isFile) {
                AppJson.json.decodeFromString<AppSettings>(file.readText())
            } else {
                AppSettings()
            }
        } catch (_: Exception) {
            AppSettings()
        }
        cache = loaded
        return loaded
    }

    @Synchronized
    override fun save(settings: AppSettings) {
        cache = settings
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(AppJson.json.encodeToString(settings))
            if (!tmp.renameTo(file)) {
                file.writeText(tmp.readText())
                tmp.delete()
            }
        } catch (_: Exception) {
            // Settings are cached in memory; a failed disk write must not crash the app.
        }
    }
}