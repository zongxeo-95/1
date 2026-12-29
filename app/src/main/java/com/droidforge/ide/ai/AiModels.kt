package com.droidforge.ide.ai

import java.util.UUID

enum class ProviderProtocol(val label: String, val badge: String) {
    OPENAI_COMPAT("OpenAI-Compatible", "OPENAI"),
    GEMINI_NATIVE("Google Gemini Native", "GEMINI"),
    ANTHROPIC("Anthropic Claude", "CLAUDE")
}

enum class AgentRole(val label: String, val shortBadge: String) {
    ANY("Đa năng / Dự phòng", "ALL"),
    ORCHESTRATOR("Điều phối", "ORCH"),
    PLANNER("Lập kế hoạch", "PLAN"),
    CODER("Lập trình", "CODE"),
    REVIEWER("Kiểm duyệt", "REV")
}

enum class RoutingStrategy(val label: String, val description: String) {
    ROLE_SPECIALIZED(
        "Phân vai + Failover",
        "Ưu tiên AI đúng vai trò (Planner/Coder/Reviewer), tự động chuyển nguồn khác khi lỗi hoặc giới hạn."
    ),
    FAILOVER_CHAIN(
        "Chuỗi dự phòng tuần tự",
        "Dùng AI ưu tiên #1, lỗi/429 tự chuyển sang #2, #3… đảm bảo không bao giờ dừng."
    ),
    ROUND_ROBIN(
        "Xoay vòng cân bằng tải",
        "Phân phối đều từng bước cho tất cả các AI đang bật để tránh vượt rate limit."
    ),
    PARALLEL_COUNCIL(
        "Hội đồng đa AI",
        "Nhiều AI cùng phân tích kế hoạch & kiểm duyệt song song, AI điều phối tổng hợp và thực thi."
    )
}

enum class TaskStatus(val label: String) {
    IDLE("Sẵn sàng"),
    PLANNING("Đang lập kế hoạch"),
    RUNNING("Đang thực thi"),
    WAITING_COOLDOWN("Chờ hồi quota"),
    PAUSED("Tạm dừng"),
    COMPLETED("Hoàn thành"),
    STOPPED("Đã dừng"),
    FAILED("Thất bại")
}

enum class PlanStepStatus {
    PENDING,
    IN_PROGRESS,
    DONE,
    FAILED,
    SKIPPED
}

enum class AgentMessageRole {
    USER,
    ASSISTANT,
    TOOL,
    SYSTEM,
    FAILOVER,
    PLAN
}

data class ApiKeyEntry(
    val id: String = UUID.randomUUID().toString().take(8),
    val label: String = "Key chính",
    val apiKey: String = "",
    val enabled: Boolean = true,
    val cooldownUntilMs: Long = 0L,
    val consecutiveFailures: Int = 0,
    val lastError: String = "",
    val totalRequests: Int = 0,
    val totalSuccess: Int = 0
) {
    fun isReady(nowMs: Long = System.currentTimeMillis()): Boolean =
        enabled && cooldownUntilMs <= nowMs

    fun remainingCooldownSec(nowMs: Long = System.currentTimeMillis()): Long =
        ((cooldownUntilMs - nowMs).coerceAtLeast(0L) + 999L) / 1000L

    fun maskedKey(): String {
        val k = apiKey.trim()
        if (k.isBlank()) return "(không cần key)"
        if (k.length <= 10) return "****${k.takeLast(3)}"
        return "${k.take(4)}…${k.takeLast(4)}"
    }
}

data class AiProviderConfig(
    val id: String = UUID.randomUUID().toString().take(10),
    val name: String,
    val presetId: String = "custom",
    val protocol: ProviderProtocol = ProviderProtocol.OPENAI_COMPAT,
    val baseUrl: String,
    val model: String,
    val apiKeys: List<ApiKeyEntry> = emptyList(),
    val enabled: Boolean = true,
    val priority: Int = 0,
    val roles: Set<AgentRole> = setOf(AgentRole.ANY),
    val temperature: Double = 0.25,
    val maxTokens: Int = 4096,
    val timeoutSeconds: Int = 90,
    val allowEmptyKey: Boolean = false,
    val lastLatencyMs: Long = 0L,
    val lastError: String = "",
    val totalRequests: Int = 0,
    val totalSuccess: Int = 0
) {
    fun effectiveKeys(): List<ApiKeyEntry> {
        if (apiKeys.isNotEmpty()) return apiKeys
        return if (allowEmptyKey) {
            listOf(ApiKeyEntry(id = "${id}_nokey", label = "Local", apiKey = "", enabled = true))
        } else {
            emptyList()
        }
    }

    fun usableKeys(nowMs: Long = System.currentTimeMillis()): List<ApiKeyEntry> =
        effectiveKeys().filter { entry ->
            entry.enabled && (allowEmptyKey || entry.apiKey.isNotBlank()) && entry.cooldownUntilMs <= nowMs
        }

    fun hasAnyConfiguredKey(): Boolean =
        allowEmptyKey || apiKeys.any { it.enabled && it.apiKey.isNotBlank() }

    fun supportsRole(role: AgentRole): Boolean =
        role == AgentRole.ANY || roles.contains(role) || roles.contains(AgentRole.ANY)

    fun minCooldownRemainingSec(nowMs: Long = System.currentTimeMillis()): Long {
        val candidates = effectiveKeys().filter { it.enabled && (allowEmptyKey || it.apiKey.isNotBlank()) }
        if (candidates.isEmpty()) return 0L
        return candidates.minOf { it.remainingCooldownSec(nowMs) }
    }
}

data class ProviderPreset(
    val id: String,
    val displayName: String,
    val protocol: ProviderProtocol,
    val baseUrl: String,
    val defaultModel: String,
    val suggestedModels: List<String>,
    val description: String,
    val accentColor: Int,
    val allowEmptyKey: Boolean = false,
    val defaultRoles: Set<AgentRole> = setOf(AgentRole.ANY)
)

object ProviderPresets {
    val all: List<ProviderPreset> = listOf(
        ProviderPreset(
            id = "gemini",
            displayName = "Google Gemini",
            protocol = ProviderProtocol.GEMINI_NATIVE,
            baseUrl = "https://generativelanguage.googleapis.com",
            defaultModel = "gemini-2.5-flash",
            suggestedModels = listOf(
                "gemini-2.5-flash",
                "gemini-2.5-pro",
                "gemini-2.5-flash-lite",
                "gemini-2.0-flash"
            ),
            description = "Nhanh, miễn phí quota cao, rất tốt cho lập kế hoạch & code",
            accentColor = 0xFF4C8DFF.toInt(),
            defaultRoles = setOf(AgentRole.ORCHESTRATOR, AgentRole.PLANNER, AgentRole.CODER, AgentRole.ANY)
        ),
        ProviderPreset(
            id = "openrouter",
            displayName = "OpenRouter",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "https://openrouter.ai/api/v1",
            defaultModel = "deepseek/deepseek-chat-v3-0324:free",
            suggestedModels = listOf(
                "deepseek/deepseek-chat-v3-0324:free",
                "deepseek/deepseek-r1:free",
                "qwen/qwen-2.5-coder-32b-instruct:free",
                "google/gemini-2.5-flash",
                "anthropic/claude-sonnet-4",
                "openai/gpt-4.1"
            ),
            description = "1 key dùng hàng trăm AI (nhiều model :free dự phòng)",
            accentColor = 0xFFA371F7.toInt(),
            defaultRoles = setOf(AgentRole.CODER, AgentRole.REVIEWER, AgentRole.ANY)
        ),
        ProviderPreset(
            id = "groq",
            displayName = "Groq Cloud",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.groq.com/openai/v1",
            defaultModel = "llama-3.3-70b-versatile",
            suggestedModels = listOf(
                "llama-3.3-70b-versatile",
                "qwen-qwq-32b",
                "deepseek-r1-distill-llama-70b",
                "llama-3.1-8b-instant"
            ),
            description = "Tốc độ siêu nhanh, phù hợp làm AI phản hồi tức thì & dự phòng",
            accentColor = 0xFFF59E0B.toInt(),
            defaultRoles = setOf(AgentRole.CODER, AgentRole.ANY)
        ),
        ProviderPreset(
            id = "openai",
            displayName = "OpenAI",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.openai.com/v1",
            defaultModel = "gpt-4.1",
            suggestedModels = listOf("gpt-4.1", "gpt-4.1-mini", "gpt-4o", "o4-mini", "o3-mini"),
            description = "Chính xác cao cho kiến trúc phức tạp & review code",
            accentColor = 0xFF22C55E.toInt(),
            defaultRoles = setOf(AgentRole.ORCHESTRATOR, AgentRole.PLANNER, AgentRole.REVIEWER)
        ),
        ProviderPreset(
            id = "anthropic",
            displayName = "Anthropic Claude",
            protocol = ProviderProtocol.ANTHROPIC,
            baseUrl = "https://api.anthropic.com",
            defaultModel = "claude-sonnet-4-20250514",
            suggestedModels = listOf(
                "claude-sonnet-4-20250514",
                "claude-3-7-sonnet-20250219",
                "claude-3-5-haiku-20241022"
            ),
            description = "Rất mạnh về agentic coding, refactor & sửa lỗi Android/Kotlin",
            accentColor = 0xFFE76F51.toInt(),
            defaultRoles = setOf(AgentRole.CODER, AgentRole.REVIEWER, AgentRole.PLANNER)
        ),
        ProviderPreset(
            id = "deepseek",
            displayName = "DeepSeek",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.deepseek.com/v1",
            defaultModel = "deepseek-chat",
            suggestedModels = listOf("deepseek-chat", "deepseek-reasoner"),
            description = "Chi phí rất rẻ, viết code & suy luận logic xuất sắc",
            accentColor = 0xFF38BDF8.toInt(),
            defaultRoles = setOf(AgentRole.CODER, AgentRole.PLANNER, AgentRole.ANY)
        ),
        ProviderPreset(
            id = "cerebras",
            displayName = "Cerebras",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.cerebras.ai/v1",
            defaultModel = "llama-3.3-70b",
            suggestedModels = listOf("llama-3.3-70b", "qwen-3-32b", "llama3.1-8b"),
            description = "Suy luận cực nhanh, có tier miễn phí làm nguồn dự phòng",
            accentColor = 0xFFFB7185.toInt(),
            defaultRoles = setOf(AgentRole.ANY)
        ),
        ProviderPreset(
            id = "mistral",
            displayName = "Mistral / Codestral",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.mistral.ai/v1",
            defaultModel = "codestral-latest",
            suggestedModels = listOf("codestral-latest", "mistral-large-latest", "mistral-small-latest"),
            description = "Codestral chuyên biệt cho lập trình & chỉnh sửa code",
            accentColor = 0xFFF97316.toInt(),
            defaultRoles = setOf(AgentRole.CODER, AgentRole.ANY)
        ),
        ProviderPreset(
            id = "xai",
            displayName = "xAI Grok",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.x.ai/v1",
            defaultModel = "grok-3-mini",
            suggestedModels = listOf("grok-3", "grok-3-mini", "grok-3-fast"),
            description = "Hỗ trợ ngữ cảnh dài & reasoning",
            accentColor = 0xFF9BA7B4.toInt(),
            defaultRoles = setOf(AgentRole.PLANNER, AgentRole.REVIEWER)
        ),
        ProviderPreset(
            id = "together",
            displayName = "Together AI",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.together.xyz/v1",
            defaultModel = "meta-llama/Llama-3.3-70B-Instruct-Turbo",
            suggestedModels = listOf(
                "meta-llama/Llama-3.3-70B-Instruct-Turbo",
                "Qwen/Qwen2.5-Coder-32B-Instruct",
                "deepseek-ai/DeepSeek-V3"
            ),
            description = "Nhiều model mã nguồn mở hiệu năng cao",
            accentColor = 0xFF6366F1.toInt(),
            defaultRoles = setOf(AgentRole.ANY)
        ),
        ProviderPreset(
            id = "fireworks",
            displayName = "Fireworks AI",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.fireworks.ai/inference/v1",
            defaultModel = "accounts/fireworks/models/deepseek-v3",
            suggestedModels = listOf(
                "accounts/fireworks/models/deepseek-v3",
                "accounts/fireworks/models/qwen2p5-coder-32b-instruct"
            ),
            description = "Hạ tầng suy luận tốc độ cao cho mã nguồn mở",
            accentColor = 0xFFEF4444.toInt(),
            defaultRoles = setOf(AgentRole.ANY)
        ),
        ProviderPreset(
            id = "siliconflow",
            displayName = "SiliconFlow",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.siliconflow.cn/v1",
            defaultModel = "Qwen/Qwen2.5-Coder-32B-Instruct",
            suggestedModels = listOf(
                "Qwen/Qwen2.5-Coder-32B-Instruct",
                "deepseek-ai/DeepSeek-V3",
                "deepseek-ai/DeepSeek-R1"
            ),
            description = "Kho model Qwen/DeepSeek giá rẻ ổn định",
            accentColor = 0xFF14B8A6.toInt(),
            defaultRoles = setOf(AgentRole.ANY)
        ),
        ProviderPreset(
            id = "ollama",
            displayName = "Ollama (Local / LAN)",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "http://192.168.1.100:11434/v1",
            defaultModel = "qwen2.5-coder:7b",
            suggestedModels = listOf("qwen2.5-coder:7b", "deepseek-r1:8b", "llama3.2:latest"),
            description = "Chạy offline không giới hạn trên PC/Termux cùng mạng LAN",
            accentColor = 0xFF3FB950.toInt(),
            allowEmptyKey = true,
            defaultRoles = setOf(AgentRole.ANY)
        ),
        ProviderPreset(
            id = "lmstudio",
            displayName = "LM Studio (Local)",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "http://127.0.0.1:1234/v1",
            defaultModel = "local-model",
            suggestedModels = listOf("local-model"),
            description = "Server OpenAI-compatible cục bộ từ LM Studio",
            accentColor = 0xFF8B5CF6.toInt(),
            allowEmptyKey = true,
            defaultRoles = setOf(AgentRole.ANY)
        ),
        ProviderPreset(
            id = "custom",
            displayName = "Custom API Endpoint",
            protocol = ProviderProtocol.OPENAI_COMPAT,
            baseUrl = "https://api.example.com/v1",
            defaultModel = "gpt-4o-mini",
            suggestedModels = emptyList(),
            description = "Bất kỳ proxy/server nào tương thích OpenAI, Gemini hoặc Claude",
            accentColor = 0xFF58A6FF.toInt(),
            defaultRoles = setOf(AgentRole.ANY)
        )
    )

    fun byId(id: String): ProviderPreset = all.firstOrNull { it.id == id } ?: all.last()
}

data class AiEngineSettings(
    val routingStrategy: RoutingStrategy = RoutingStrategy.ROLE_SPECIALIZED,
    val maxRetriesPerKey: Int = 2,
    val maxAgentSteps: Int = 40,
    val rateLimitCooldownSec: Int = 60,
    val errorCooldownSec: Int = 20,
    val infiniteWaitOnAllCooldown: Boolean = true,
    val autoSyntaxCheck: Boolean = true,
    val runInForegroundService: Boolean = true,
    val maxContextMessages: Int = 28
)

data class LlmMessage(
    val role: String, // "user" or "assistant"
    val content: String
)

data class PlanStep(
    val id: String = UUID.randomUUID().toString().take(6),
    val title: String,
    val status: PlanStepStatus = PlanStepStatus.PENDING,
    val assignedRole: AgentRole = AgentRole.ANY,
    val assignedModel: String = ""
)

data class AgentTimelineItem(
    val id: String = UUID.randomUUID().toString().take(8),
    val role: AgentMessageRole,
    val title: String = "",
    val content: String,
    val providerName: String = "",
    val modelName: String = "",
    val toolName: String = "",
    val filePath: String? = null,
    val diffPreview: String? = null,
    val isError: Boolean = false,
    val latencyMs: Long = 0L,
    val timestamp: Long = System.currentTimeMillis()
)

data class AgentTaskSession(
    val id: String = UUID.randomUUID().toString().take(10),
    val projectId: String? = null,
    val projectName: String? = null,
    val title: String,
    val goal: String,
    val status: TaskStatus = TaskStatus.IDLE,
    val planSteps: List<PlanStep> = emptyList(),
    val timeline: List<AgentTimelineItem> = emptyList(),
    val conversationHistory: List<LlmMessage> = emptyList(),
    val changedFiles: List<String> = emptyList(),
    val stepCount: Int = 0,
    val failoverCount: Int = 0,
    val retryCount: Int = 0,
    val activeProviderName: String = "",
    val activeModelName: String = "",
    val activeRole: AgentRole = AgentRole.ORCHESTRATOR,
    val cooldownMessage: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

data class AiPoolSnapshot(
    val totalProviders: Int,
    val enabledProviders: Int,
    val totalKeys: Int,
    val readyKeys: Int,
    val cooldownKeys: Int,
    val minCooldownSec: Long
)
