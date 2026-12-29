package com.droidforge.ide.ai

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

enum class LlmErrorKind {
    RATE_LIMIT,
    QUOTA_EXHAUSTED,
    AUTH_INVALID,
    MODEL_NOT_FOUND,
    SERVER_ERROR,
    TIMEOUT,
    NETWORK,
    BAD_REQUEST,
    EMPTY_RESPONSE,
    UNKNOWN
}

sealed class LlmCallResult {
    data class Success(
        val text: String,
        val latencyMs: Long,
        val provider: AiProviderConfig,
        val apiKey: ApiKeyEntry
    ) : LlmCallResult()

    data class Failure(
        val kind: LlmErrorKind,
        val message: String,
        val httpCode: Int = 0,
        val retryAfterSec: Long? = null,
        val latencyMs: Long = 0L
    ) : LlmCallResult()
}

class MultiProviderLlmClient {

    private val gson = Gson()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()
    private val baseClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(45, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private fun clientFor(timeoutSec: Int): OkHttpClient {
        val t = timeoutSec.coerceIn(15, 240).toLong()
        return baseClient.newBuilder()
            .readTimeout(t, TimeUnit.SECONDS)
            .callTimeout(t + 20L, TimeUnit.SECONDS)
            .build()
    }

    suspend fun chat(
        provider: AiProviderConfig,
        apiKey: ApiKeyEntry,
        systemPrompt: String,
        messages: List<LlmMessage>
    ): LlmCallResult = withContext(Dispatchers.IO) {
        val startMs = System.currentTimeMillis()
        try {
            val request = when (provider.protocol) {
                ProviderProtocol.OPENAI_COMPAT -> buildOpenAiRequest(provider, apiKey, systemPrompt, messages)
                ProviderProtocol.GEMINI_NATIVE -> buildGeminiRequest(provider, apiKey, systemPrompt, messages)
                ProviderProtocol.ANTHROPIC -> buildAnthropicRequest(provider, apiKey, systemPrompt, messages)
            }

            val response = clientFor(provider.timeoutSeconds).newCall(request).execute()
            val latencyMs = System.currentTimeMillis() - startMs
            response.use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                val retryAfter = resp.header("Retry-After")?.trim()?.toLongOrNull()

                if (!resp.isSuccessful) {
                    val extracted = extractErrorMessage(rawBody).ifBlank { resp.message }
                    val kind = classifyHttpError(resp.code, extracted)
                    return@withContext LlmCallResult.Failure(
                        kind = kind,
                        message = "HTTP ${resp.code}: $extracted",
                        httpCode = resp.code,
                        retryAfterSec = retryAfter,
                        latencyMs = latencyMs
                    )
                }

                val text = when (provider.protocol) {
                    ProviderProtocol.OPENAI_COMPAT -> parseOpenAiResponse(rawBody)
                    ProviderProtocol.GEMINI_NATIVE -> parseGeminiResponse(rawBody)
                    ProviderProtocol.ANTHROPIC -> parseAnthropicResponse(rawBody)
                }.trim()

                if (text.isBlank()) {
                    return@withContext LlmCallResult.Failure(
                        kind = LlmErrorKind.EMPTY_RESPONSE,
                        message = "AI trả về nội dung rỗng",
                        httpCode = resp.code,
                        latencyMs = latencyMs
                    )
                }

                LlmCallResult.Success(
                    text = text,
                    latencyMs = latencyMs,
                    provider = provider,
                    apiKey = apiKey
                )
            }
        } catch (e: SocketTimeoutException) {
            LlmCallResult.Failure(
                kind = LlmErrorKind.TIMEOUT,
                message = "Quá thời gian chờ (${provider.timeoutSeconds}s): ${e.message ?: "timeout"}",
                latencyMs = System.currentTimeMillis() - startMs
            )
        } catch (e: IOException) {
            LlmCallResult.Failure(
                kind = LlmErrorKind.NETWORK,
                message = "Lỗi kết nối mạng: ${e.message ?: e.javaClass.simpleName}",
                latencyMs = System.currentTimeMillis() - startMs
            )
        } catch (e: Exception) {
            LlmCallResult.Failure(
                kind = LlmErrorKind.UNKNOWN,
                message = "Lỗi gọi API: ${e.message ?: e.javaClass.simpleName}",
                latencyMs = System.currentTimeMillis() - startMs
            )
        }
    }

    suspend fun testConnection(provider: AiProviderConfig, apiKey: ApiKeyEntry): LlmCallResult {
        val testProvider = provider.copy(
            maxTokens = minOf(provider.maxTokens, 64),
            timeoutSeconds = minOf(provider.timeoutSeconds, 30)
        )
        return chat(
            provider = testProvider,
            apiKey = apiKey,
            systemPrompt = "Reply briefly with OK.",
            messages = listOf(LlmMessage("user", "Say OK"))
        )
    }

    // region OpenAI-Compatible

    private fun buildOpenAiRequest(
        provider: AiProviderConfig,
        apiKey: ApiKeyEntry,
        systemPrompt: String,
        messages: List<LlmMessage>
    ): Request {
        val cleanBase = provider.baseUrl.trim().trimEnd('/')
        val url = when {
            cleanBase.endsWith("/chat/completions") -> cleanBase
            else -> "$cleanBase/chat/completions"
        }

        val arr = JsonArray()
        if (systemPrompt.isNotBlank()) {
            arr.add(JsonObject().apply {
                addProperty("role", "system")
                addProperty("content", systemPrompt)
            })
        }
        for (m in messages) {
            arr.add(JsonObject().apply {
                addProperty("role", if (m.role == "assistant") "assistant" else "user")
                addProperty("content", m.content)
            })
        }

        val body = JsonObject().apply {
            addProperty("model", provider.model.trim())
            add("messages", arr)
            val isReasoning = provider.model.contains("o1", ignoreCase = true) ||
                provider.model.contains("o3", ignoreCase = true) ||
                provider.model.contains("o4", ignoreCase = true)
            if (!isReasoning) {
                addProperty("temperature", provider.temperature)
                addProperty("max_tokens", provider.maxTokens.coerceIn(64, 16384))
            } else {
                addProperty("max_completion_tokens", provider.maxTokens.coerceIn(256, 16384))
            }
        }

        val builder = Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .post(gson.toJson(body).toRequestBody(jsonMediaType))

        val key = apiKey.apiKey.trim()
        if (key.isNotBlank()) {
            builder.header("Authorization", "Bearer $key")
        }
        if (url.contains("openrouter.ai", ignoreCase = true)) {
            builder.header("HTTP-Referer", "https://antigravity.local")
            builder.header("X-Title", "Antigravity Android IDE")
        }
        return builder.build()
    }

    private fun parseOpenAiResponse(raw: String): String {
        val root = JsonParser.parseString(raw).asJsonObject
        val choices = root.getAsJsonArray("choices") ?: return ""
        if (choices.size() == 0) return ""
        val first = choices[0].asJsonObject
        val msg = first.getAsJsonObject("message") ?: return ""
        val content = msg.get("content")
        return when {
            content == null || content.isJsonNull -> {
                msg.get("reasoning_content")?.asString.orEmpty()
            }
            content.isJsonPrimitive -> content.asString
            content.isJsonArray -> {
                buildString {
                    content.asJsonArray.forEach { el ->
                        if (el.isJsonObject) {
                            el.asJsonObject.get("text")?.asString?.let { append(it) }
                        }
                    }
                }
            }
            else -> ""
        }
    }

    // endregion

    // region Google Gemini Native

    private fun buildGeminiRequest(
        provider: AiProviderConfig,
        apiKey: ApiKeyEntry,
        systemPrompt: String,
        messages: List<LlmMessage>
    ): Request {
        val cleanBase = provider.baseUrl.trim().trimEnd('/')
        val modelPath = provider.model.trim().removePrefix("models/")
        val encodedKey = URLEncoder.encode(apiKey.apiKey.trim(), "UTF-8")
        val url = if (cleanBase.contains(":generateContent")) {
            if (cleanBase.contains("key=")) cleanBase else "$cleanBase?key=$encodedKey"
        } else {
            "$cleanBase/v1beta/models/$modelPath:generateContent?key=$encodedKey"
        }

        val contents = JsonArray()
        // Merge consecutive same-role messages for Gemini strict alternating requirement
        val merged = mergeConsecutive(messages)
        for (m in merged) {
            val geminiRole = if (m.role == "assistant") "model" else "user"
            contents.add(JsonObject().apply {
                addProperty("role", geminiRole)
                add("parts", JsonArray().apply {
                    add(JsonObject().apply { addProperty("text", m.content) })
                })
            })
        }

        val body = JsonObject().apply {
            if (systemPrompt.isNotBlank()) {
                add("systemInstruction", JsonObject().apply {
                    add("parts", JsonArray().apply {
                        add(JsonObject().apply { addProperty("text", systemPrompt) })
                    })
                })
            }
            add("contents", contents)
            add("generationConfig", JsonObject().apply {
                addProperty("temperature", provider.temperature)
                addProperty("maxOutputTokens", provider.maxTokens.coerceIn(64, 16384))
            })
        }

        return Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .post(gson.toJson(body).toRequestBody(jsonMediaType))
            .build()
    }

    private fun parseGeminiResponse(raw: String): String {
        val root = JsonParser.parseString(raw).asJsonObject
        val candidates = root.getAsJsonArray("candidates") ?: return ""
        if (candidates.size() == 0) return ""
        val parts = candidates[0].asJsonObject
            .getAsJsonObject("content")
            ?.getAsJsonArray("parts") ?: return ""
        return buildString {
            for (el in parts) {
                val obj = el.asJsonObject
                // Skip internal thought parts if present so action JSON stays clean
                val isThought = obj.get("thought")?.asBoolean == true
                if (!isThought) {
                    obj.get("text")?.asString?.let { append(it) }
                }
            }
        }
    }

    // endregion

    // region Anthropic Claude

    private fun buildAnthropicRequest(
        provider: AiProviderConfig,
        apiKey: ApiKeyEntry,
        systemPrompt: String,
        messages: List<LlmMessage>
    ): Request {
        val cleanBase = provider.baseUrl.trim().trimEnd('/')
        val url = when {
            cleanBase.endsWith("/messages") -> cleanBase
            cleanBase.endsWith("/v1") -> "$cleanBase/messages"
            else -> "$cleanBase/v1/messages"
        }

        val merged = mergeConsecutive(messages)
        val arr = JsonArray()
        for (m in merged) {
            arr.add(JsonObject().apply {
                addProperty("role", if (m.role == "assistant") "assistant" else "user")
                addProperty("content", m.content)
            })
        }
        // Anthropic requires the first message to be from user
        if (arr.size() > 0 && arr[0].asJsonObject.get("role").asString != "user") {
            val userStub = JsonObject().apply {
                addProperty("role", "user")
                addProperty("content", "Continue the task.")
            }
            val fixed = JsonArray().apply {
                add(userStub)
                arr.forEach { add(it) }
            }
            return buildAnthropicHttpReq(url, provider, apiKey, systemPrompt, fixed)
        }
        return buildAnthropicHttpReq(url, provider, apiKey, systemPrompt, arr)
    }

    private fun buildAnthropicHttpReq(
        url: String,
        provider: AiProviderConfig,
        apiKey: ApiKeyEntry,
        systemPrompt: String,
        messages: JsonArray
    ): Request {
        val body = JsonObject().apply {
            addProperty("model", provider.model.trim())
            addProperty("max_tokens", provider.maxTokens.coerceIn(64, 8192))
            addProperty("temperature", provider.temperature)
            if (systemPrompt.isNotBlank()) {
                addProperty("system", systemPrompt)
            }
            add("messages", messages)
        }
        return Request.Builder()
            .url(url)
            .header("Content-Type", "application/json")
            .header("x-api-key", apiKey.apiKey.trim())
            .header("anthropic-version", "2023-06-01")
            .post(gson.toJson(body).toRequestBody(jsonMediaType))
            .build()
    }

    private fun parseAnthropicResponse(raw: String): String {
        val root = JsonParser.parseString(raw).asJsonObject
        val content = root.getAsJsonArray("content") ?: return ""
        return buildString {
            for (el in content) {
                val obj = el.asJsonObject
                if (obj.get("type")?.asString == "text") {
                    obj.get("text")?.asString?.let { append(it) }
                }
            }
        }
    }

    // endregion

    private fun mergeConsecutive(messages: List<LlmMessage>): List<LlmMessage> {
        if (messages.isEmpty()) return emptyList()
        val out = mutableListOf<LlmMessage>()
        for (m in messages) {
            val normalizedRole = if (m.role == "assistant") "assistant" else "user"
            if (out.isNotEmpty() && out.last().role == normalizedRole) {
                val prev = out.removeAt(out.lastIndex)
                out.add(LlmMessage(normalizedRole, "${prev.content}\n\n${m.content}"))
            } else {
                out.add(LlmMessage(normalizedRole, m.content))
            }
        }
        return out
    }

    private fun extractErrorMessage(raw: String): String {
        if (raw.isBlank()) return ""
        return runCatching {
            val obj = JsonParser.parseString(raw).asJsonObject
            when {
                obj.has("error") -> {
                    val err = obj.get("error")
                    when {
                        err.isJsonObject -> err.asJsonObject.get("message")?.asString ?: err.toString()
                        err.isJsonPrimitive -> err.asString
                        else -> raw
                    }
                }
                obj.has("message") -> obj.get("message").asString
                else -> raw
            }
        }.getOrDefault(raw).take(300)
    }

    private fun classifyHttpError(code: Int, message: String): LlmErrorKind {
        val lower = message.lowercase()
        return when {
            code == 429 || "rate limit" in lower || "too many requests" in lower || "resource_exhausted" in lower ->
                LlmErrorKind.RATE_LIMIT
            "insufficient_quota" in lower || "billing" in lower || "exceeded your current quota" in lower || "credit" in lower ->
                LlmErrorKind.QUOTA_EXHAUSTED
            code == 401 || code == 403 || "invalid api key" in lower || "unauthorized" in lower ->
                LlmErrorKind.AUTH_INVALID
            code == 404 || "model not found" in lower || "does not exist" in lower ->
                LlmErrorKind.MODEL_NOT_FOUND
            code == 400 ->
                LlmErrorKind.BAD_REQUEST
            code in 500..599 || "overloaded" in lower ->
                LlmErrorKind.SERVER_ERROR
            else -> LlmErrorKind.UNKNOWN
        }
    }
}
