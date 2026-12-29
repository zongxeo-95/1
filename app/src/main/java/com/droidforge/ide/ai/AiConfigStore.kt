package com.droidforge.ide.ai

import android.content.Context
import com.droidforge.ide.DroidForgeApp
import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import java.io.File

class AiConfigStore(context: Context = DroidForgeApp.instance) {

    private val prefs = context.getSharedPreferences("antigravity_ai_prefs", Context.MODE_PRIVATE)
    private val gson: Gson = GsonBuilder().setPrettyPrinting().create()
    private val sessionsDir = File(context.filesDir, "agent_sessions").apply { mkdirs() }
    private val workspacesDir = File(context.filesDir, "agent_workspaces").apply { mkdirs() }

    private val lock = Any()

    // region Providers

    fun loadProviders(): List<AiProviderConfig> = synchronized(lock) {
        val json = prefs.getString(KEY_PROVIDERS, null) ?: return emptyList()
        val type = object : TypeToken<List<AiProviderConfig>>() {}.type
        return runCatching {
            gson.fromJson<List<AiProviderConfig>>(json, type)
                ?.sortedBy { it.priority }
                ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun saveProviders(providers: List<AiProviderConfig>) = synchronized(lock) {
        val normalized = providers
            .sortedBy { it.priority }
            .mapIndexed { idx, p -> p.copy(priority = idx) }
        prefs.edit().putString(KEY_PROVIDERS, gson.toJson(normalized)).apply()
    }

    fun upsertProvider(provider: AiProviderConfig) = synchronized(lock) {
        val list = loadProviders().toMutableList()
        val idx = list.indexOfFirst { it.id == provider.id }
        if (idx >= 0) {
            list[idx] = provider
        } else {
            val nextPriority = (list.maxOfOrNull { it.priority } ?: -1) + 1
            list.add(provider.copy(priority = nextPriority))
        }
        saveProviders(list)
    }

    fun deleteProvider(id: String) = synchronized(lock) {
        val list = loadProviders().filterNot { it.id == id }
        saveProviders(list)
    }

    fun moveProvider(id: String, delta: Int) = synchronized(lock) {
        val list = loadProviders().toMutableList()
        val idx = list.indexOfFirst { it.id == id }
        if (idx < 0) return
        val target = (idx + delta).coerceIn(0, list.lastIndex)
        if (idx == target) return
        val item = list.removeAt(idx)
        list.add(target, item)
        saveProviders(list.mapIndexed { i, p -> p.copy(priority = i) })
    }

    fun recordCallSuccess(providerId: String, keyId: String, latencyMs: Long) = synchronized(lock) {
        val list = loadProviders().map { p ->
            if (p.id != providerId) return@map p
            val updatedKeys = p.apiKeys.map { k ->
                if (k.id != keyId) k else k.copy(
                    cooldownUntilMs = 0L,
                    consecutiveFailures = 0,
                    lastError = "",
                    totalRequests = k.totalRequests + 1,
                    totalSuccess = k.totalSuccess + 1
                )
            }
            p.copy(
                apiKeys = updatedKeys,
                lastLatencyMs = latencyMs,
                lastError = "",
                totalRequests = p.totalRequests + 1,
                totalSuccess = p.totalSuccess + 1
            )
        }
        saveProviders(list)
    }

    fun recordCallFailure(
        providerId: String,
        keyId: String,
        errorMessage: String,
        cooldownSec: Long
    ) = synchronized(lock) {
        val until = if (cooldownSec > 0) System.currentTimeMillis() + cooldownSec * 1000L else 0L
        val list = loadProviders().map { p ->
            if (p.id != providerId) return@map p
            val updatedKeys = p.apiKeys.map { k ->
                if (k.id != keyId) k else k.copy(
                    cooldownUntilMs = maxOf(k.cooldownUntilMs, until),
                    consecutiveFailures = k.consecutiveFailures + 1,
                    lastError = errorMessage.take(240),
                    totalRequests = k.totalRequests + 1
                )
            }
            p.copy(
                apiKeys = updatedKeys,
                lastError = errorMessage.take(240),
                totalRequests = p.totalRequests + 1
            )
        }
        saveProviders(list)
    }

    fun resetAllCooldowns() = synchronized(lock) {
        val list = loadProviders().map { p ->
            p.copy(
                lastError = "",
                apiKeys = p.apiKeys.map { k ->
                    k.copy(cooldownUntilMs = 0L, consecutiveFailures = 0, lastError = "")
                }
            )
        }
        saveProviders(list)
    }

    fun getPoolSnapshot(nowMs: Long = System.currentTimeMillis()): AiPoolSnapshot {
        val all = loadProviders()
        val enabled = all.filter { it.enabled && it.hasAnyConfiguredKey() }
        var totalKeys = 0
        var readyKeys = 0
        var cooldownKeys = 0
        var minCooldown = Long.MAX_VALUE

        for (p in enabled) {
            val keys = p.effectiveKeys().filter { it.enabled && (p.allowEmptyKey || it.apiKey.isNotBlank()) }
            totalKeys += keys.size
            for (k in keys) {
                if (k.cooldownUntilMs <= nowMs) {
                    readyKeys++
                } else {
                    cooldownKeys++
                    val rem = k.remainingCooldownSec(nowMs)
                    if (rem < minCooldown) minCooldown = rem
                }
            }
        }
        return AiPoolSnapshot(
            totalProviders = all.size,
            enabledProviders = enabled.size,
            totalKeys = totalKeys,
            readyKeys = readyKeys,
            cooldownKeys = cooldownKeys,
            minCooldownSec = if (minCooldown == Long.MAX_VALUE) 0L else minCooldown
        )
    }

    fun exportProvidersJson(): String = gson.toJson(loadProviders())

    fun importProvidersJson(json: String, replace: Boolean): Int {
        val type = object : TypeToken<List<AiProviderConfig>>() {}.type
        val imported = gson.fromJson<List<AiProviderConfig>>(json, type)
            ?: error("Định dạng JSON không hợp lệ")
        val cleaned = imported.filter { it.name.isNotBlank() && it.baseUrl.isNotBlank() && it.model.isNotBlank() }
        if (cleaned.isEmpty()) error("Không tìm thấy cấu hình AI hợp lệ trong JSON")
        synchronized(lock) {
            if (replace) {
                saveProviders(cleaned.mapIndexed { idx, p -> p.copy(priority = idx) })
            } else {
                val existing = loadProviders().toMutableList()
                val existingIds = existing.map { it.id }.toSet()
                for (p in cleaned) {
                    val safe = if (p.id in existingIds) p.copy(id = "${p.id}_${System.currentTimeMillis() % 10000}") else p
                    existing.add(safe.copy(priority = existing.size))
                }
                saveProviders(existing)
            }
        }
        return cleaned.size
    }

    // endregion

    // region Settings

    fun loadSettings(): AiEngineSettings {
        val json = prefs.getString(KEY_SETTINGS, null) ?: return AiEngineSettings()
        return runCatching { gson.fromJson(json, AiEngineSettings::class.java) }.getOrDefault(AiEngineSettings())
    }

    fun saveSettings(settings: AiEngineSettings) {
        prefs.edit().putString(KEY_SETTINGS, gson.toJson(settings)).apply()
    }

    // endregion

    // region Sessions

    fun workspaceDirFor(sessionId: String): File =
        File(workspacesDir, sessionId).apply { mkdirs() }

    fun saveSession(session: AgentTaskSession) = synchronized(lock) {
        val file = File(sessionsDir, "${session.id}.json")
        val tmp = File(sessionsDir, "${session.id}.json.tmp")
        tmp.writeText(gson.toJson(session))
        tmp.renameTo(file)
        prefs.edit().putString(KEY_LAST_SESSION_ID, session.id).apply()
    }

    fun loadSession(sessionId: String): AgentTaskSession? = synchronized(lock) {
        val file = File(sessionsDir, "$sessionId.json")
        if (!file.exists()) return null
        return runCatching { gson.fromJson(file.readText(), AgentTaskSession::class.java) }.getOrNull()
    }

    fun listSessions(projectId: String? = null): List<AgentTaskSession> = synchronized(lock) {
        sessionsDir.listFiles { f -> f.isFile && f.extension == "json" }
            ?.mapNotNull { file ->
                runCatching { gson.fromJson(file.readText(), AgentTaskSession::class.java) }.getOrNull()
            }
            ?.filter { projectId == null || it.projectId == projectId }
            ?.sortedByDescending { it.updatedAt }
            ?: emptyList()
    }

    fun deleteSession(sessionId: String) = synchronized(lock) {
        File(sessionsDir, "$sessionId.json").delete()
        File(workspacesDir, sessionId).deleteRecursively()
        if (prefs.getString(KEY_LAST_SESSION_ID, null) == sessionId) {
            prefs.edit().remove(KEY_LAST_SESSION_ID).apply()
        }
    }

    fun getLastSessionId(): String? = prefs.getString(KEY_LAST_SESSION_ID, null)

    // endregion

    companion object {
        private const val KEY_PROVIDERS = "ai_providers_json"
        private const val KEY_SETTINGS = "ai_engine_settings_json"
        private const val KEY_LAST_SESSION_ID = "last_agent_session_id"
    }
}
