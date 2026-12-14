package com.aistudio.atlas.tools

import com.aistudio.atlas.domain.tools.AtlasTool
import com.aistudio.atlas.domain.tools.ToolRegistry
import java.io.File

object ToolFactory {
    fun builtinTools(): List<AtlasTool> = fileTools() + listOf<AtlasTool>(
        ShellExecTool(),
        ShellStatusTool(),
        WebSearchTool(),
        WebFetchTool(),
        HttpRequestTool(),
        DelegateTaskTool(),
        MemorySaveTool(),
        MemorySearchTool(),
        MemoryListTool(),
        MemoryDeleteTool(),
        TaskAddTool(),
        TaskListTool(),
        TaskUpdateTool(),
        TaskDeleteTool(),
        SkillSaveTool(),
        SkillListTool(),
        SkillGetTool(),
        SkillDeleteTool(),
        CustomToolCreateTool(),
        CustomToolListTool(),
        CustomToolDeleteTool()
    ) + deviceTools() + screenTools()

    fun loadCustomTools(workspace: File, registry: ToolRegistry): List<String> {
        val (metas, invalid) = CustomToolStore.loadAll(workspace)
        metas.forEach { registry.register(DynamicCustomTool(it)) }
        return invalid
    }
}