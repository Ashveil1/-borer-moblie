package com.aistudio.atlas.di

import android.content.Context
import androidx.room.Room
import com.aistudio.atlas.data.db.AtlasDatabase
import com.aistudio.atlas.data.db.RoomMemoryRepository
import com.aistudio.atlas.data.db.RoomReminderRepository
import com.aistudio.atlas.data.db.RoomSessionRepository
import com.aistudio.atlas.data.db.RoomSkillRepository
import com.aistudio.atlas.data.db.RoomTaskRepository
import com.aistudio.atlas.data.device.AndroidDeviceServices
import com.aistudio.atlas.data.mcp.McpStdioClient
import com.aistudio.atlas.data.provider.ProviderFactory
import com.aistudio.atlas.data.search.WebSearchService
import com.aistudio.atlas.data.settings.FileSettingsRepository
import com.aistudio.atlas.data.shell.RootShell
import com.aistudio.atlas.data.voice.LocalWhisper
import com.aistudio.atlas.data.voice.TtsModelStore
import com.aistudio.atlas.data.voice.VoiceTranscriber
import com.aistudio.atlas.domain.agent.AgentEngine
import com.aistudio.atlas.domain.tools.ToolContext
import com.aistudio.atlas.domain.tools.ToolRegistry
import com.aistudio.atlas.tools.ToolFactory
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AppContainer(context: Context) {
    val appContext: Context = context.applicationContext

    val database: AtlasDatabase = Room.databaseBuilder(appContext, AtlasDatabase::class.java, "atlas.db").build()

    val sessions = RoomSessionRepository(database)
    val memory = RoomMemoryRepository(database)
    val tasks = RoomTaskRepository(database)
    val skills = RoomSkillRepository(database)
    val reminders = RoomReminderRepository(database)

    val settingsRepository = FileSettingsRepository(File(appContext.filesDir, "settings.json"))

    val workspace: File = (appContext.getExternalFilesDir("workspace") ?: File(appContext.filesDir, "workspace"))
        .apply { mkdirs() }

    val shell = RootShell(workspace) { settingsRepository.load().distro }
    val mcpClient = McpStdioClient(
        commandProvider = { settingsRepository.load().whsearchCommand },
        starter = { command -> shell.startInteractive(command) },
        debug = { debugLog("mcp: $it") }
    )
    val search = WebSearchService(
        tinyFishKeyProvider = { settingsRepository.load().tinyFishApiKey },
        whsearchCommandProvider = { settingsRepository.load().whsearchCommand },
        mcpClient = mcpClient
    )
    val device = AndroidDeviceServices(appContext, shell)

    val localWhisper = LocalWhisper(appContext) { message -> debugLog(message) }
    val voiceTranscriber = VoiceTranscriber(localWhisper, shell) { message -> debugLog(message) }
    val ttsModelStore = TtsModelStore(appContext) { message -> debugLog(message) }

    val registry: ToolRegistry = ToolRegistry(ToolFactory.builtinTools())

    private val debugLock = Any()
    private val debugFile = File(workspace, ".atlas/atlas-debug.log")

    fun debugLog(message: String) {
        val line = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()) + " " + message.replace("\n", "\\n")
        synchronized(debugLock) {
            try {
                debugFile.parentFile?.mkdirs()
                debugFile.appendText(line + "\n")
            } catch (_: Exception) {
            }
        }
    }

    val engine: AgentEngine = AgentEngine(
        sessions = sessions,
        memory = memory,
        tasks = tasks,
        skills = skills,
        settingsProvider = { settingsRepository.load() },
        clientFactory = { config -> ProviderFactory.create(config) },
        registry = registry,
        contextFactory = { isSubagent, delegate ->
            ToolContext(
                workspace = workspace,
                sessions = sessions,
                memory = memory,
                tasks = tasks,
                skills = skills,
                reminders = reminders,
                settings = { settingsRepository.load() },
                shell = shell,
                search = search,
                device = device,
                registry = registry,
                isSubagent = isSubagent,
                delegate = delegate
            )
        },
        debugLog = { debugLog(it) }
    )

    init {
        val invalid = ToolFactory.loadCustomTools(workspace, registry)
        if (invalid.isNotEmpty()) {
            debugLog("custom tools skipped (invalid tool.json): ${invalid.joinToString(", ")}")
        }
        debugLog("app start workspace=${workspace.absolutePath} tools=${registry.names().size}")
    }
}