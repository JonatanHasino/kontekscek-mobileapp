package com.aldointelligence.kontekscek.backend

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Provider OpenAI-compatible (OpenAI, OpenRouter, Groq, dsb).
 * API key HANYA dari environment, tidak pernah ditulis ke log/APK.
 */
class OpenAiCompatibleProvider(
    private val baseUrl: String,
    private val apiKey: String,
    private val modelFast: String,
    private val modelDeep: String,
    private val jsonMode: Boolean = true,
    private val fallbackModel: String? = null,
    private val maxTokens: Int = 3000,
) : LlmProvider {

    private val http =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build()

    override suspend fun analyze(request: AnalyzeRequest): AnalyzeResponse {
        val primary = if (request.depth.equals("DEEP", ignoreCase = true)) modelDeep else modelFast
        val models = listOfNotNull(primary, fallbackModel?.trim()?.takeIf { it.isNotBlank() && it != primary })
        var lastMessage = "Model tidak mengembalikan JSON yang valid."

        models.forEachIndexed { index, model ->
            try {
                val first = callModel(request, model, extraInstruction = null, maxTokens = maxTokens, jsonMode = jsonMode)
                decode(first)?.let { return it }

                val retry =
                    callModel(
                        request,
                        model,
                        extraInstruction = "Return ONLY valid JSON matching the schema. No markdown.",
                        maxTokens = (maxTokens + 1000).coerceAtMost(8_000),
                        jsonMode = jsonMode,
                    )
                decode(retry)?.let { return it }
                lastMessage = "Model tidak mengembalikan JSON yang valid."
            } catch (e: AnalysisException) {
                lastMessage = e.message
                if (index == models.lastIndex || e.code != "PROVIDER_UNAVAILABLE") {
                    throw e
                }
            }
        }

        throw AnalysisException("ANALYSIS_FAILED", lastMessage, 502)
    }

    private fun callModel(
        request: AnalyzeRequest,
        model: String,
        extraInstruction: String?,
        maxTokens: Int,
        jsonMode: Boolean,
    ): String {
        val system = loadSystemPrompt() + if (extraInstruction != null) "\n\n$extraInstruction" else ""
        val userContent = buildString {
            append("<user_prompt>").append(request.prompt.escapeTags()).append("</user_prompt>")
            request.output?.takeIf { it.isNotBlank() }?.let {
                append("\n<ai_output>").append(it.escapeTags()).append("</ai_output>")
            }
            request.brief?.takeIf { it.isNotBlank() }?.let {
                append("\n<attached_brief>").append(it.escapeTags()).append("</attached_brief>")
            }
            request.contextPreset?.let { preset ->
                val hasContent =
                    !preset.objective.isNullOrBlank() ||
                        !preset.audience.isNullOrBlank() ||
                        preset.forbidden.isNotEmpty()
                if (hasContent) {
                    append("\n<context_preset>")
                    preset.objective?.takeIf { it.isNotBlank() }?.let {
                        append("objective: ").append(it.escapeTags()).append("\n")
                    }
                    preset.audience?.takeIf { it.isNotBlank() }?.let {
                        append("audience: ").append(it.escapeTags()).append("\n")
                    }
                    preset.forbidden.takeIf { it.isNotEmpty() }?.let {
                        append("forbidden: ").append(it.joinToString(", ") { item -> item.escapeTags() }).append("\n")
                    }
                    append("</context_preset>")
                }
            }
        }

        val messages =
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("role", "system")
                        put("content", system)
                    },
                )
                add(
                    buildJsonObject {
                        put("role", "user")
                        put("content", userContent)
                    },
                )
            }
        val payload =
            buildJsonObject {
                put("model", model)
                put("temperature", 0.1)
                put("max_tokens", maxTokens)
                if (jsonMode) {
                    put("response_format", buildJsonObject { put("type", "json_object") })
                }
                put("messages", messages)
            }

        val first = post(payload)
        if (first.statusCode() in 200..299) {
            return extractContent(first.body(), model)
        }

        // Sebagian endpoint OpenAI-compatible menolak response_format.
        if (first.statusCode() == 400 && jsonMode && first.body().contains("response_format", ignoreCase = true)) {
            return callModel(request, model, extraInstruction, maxTokens, jsonMode = false)
        }

        if (first.statusCode() in RETRYABLE_STATUS) {
            Thread.sleep(700)
            val second = post(payload)
            if (second.statusCode() in 200..299) {
                return extractContent(second.body(), model)
            }
            logStatus(second.statusCode(), model)
            throw providerError(second.statusCode())
        }

        logStatus(first.statusCode(), model)
        throw providerError(first.statusCode())
    }

    private fun post(payload: JsonObject): HttpResponse<String> {
        val httpRequest =
            HttpRequest.newBuilder()
                .uri(URI.create("${baseUrl.trimEnd('/')}/chat/completions"))
                .timeout(Duration.ofSeconds(45))
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload.toString()))
                .build()

        return runCatching { http.send(httpRequest, HttpResponse.BodyHandlers.ofString()) }
            .getOrElse { throw AnalysisException("PROVIDER_UNAVAILABLE", "Penyedia AI tidak dapat dihubungi.", 503) }
    }

    private fun extractContent(body: String, model: String): String {
        val root =
            runCatching { ApiJson.parseToJsonElement(body).jsonObject }.getOrNull()
                ?: throw AnalysisException("ANALYSIS_FAILED", "Respons penyedia tidak valid.", 502)
        val choice =
            root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?: throw AnalysisException("ANALYSIS_FAILED", "Respons penyedia kosong.", 502)
        val content =
            choice["message"]?.jsonObject
                ?.get("content")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() }
                ?: throw AnalysisException("ANALYSIS_FAILED", "Respons penyedia kosong.", 502)

        val finishReason =
            runCatching { choice["finish_reason"]?.jsonPrimitive?.contentOrNull }.getOrNull()
        if (finishReason == "length") {
            System.err.println("LLM finish_reason=length model=$model max_tokens")
        }
        return content
    }

    private fun providerError(status: Int): AnalysisException =
        AnalysisException(
            "PROVIDER_UNAVAILABLE",
            when (status) {
                429, 503 -> "Penyedia AI sedang sibuk. Coba lagi sebentar."
                else -> "Penyedia AI menolak permintaan."
            },
            503,
        )

    private fun logStatus(status: Int, model: String) {
        // Metadata saja: jangan pernah log isi prompt/jawaban.
        System.err.println("LLM status=$status model=$model")
    }

    private fun decode(raw: String): AnalyzeResponse? {
        val json = ProviderJson.extractObject(raw) ?: return null
        return runCatching { ApiJson.decodeFromString(AnalyzeResponse.serializer(), json) }.getOrNull()
    }

    private fun loadSystemPrompt(): String =
        javaClass.classLoader.getResource("analyzer_system_prompt_v1.txt")?.readText()
            ?: "You are Prompt Coach. Return only JSON per schema."

    private fun String.escapeTags(): String = replace("<", "&lt;").replace(">", "&gt;")

    companion object {
        private val RETRYABLE_STATUS = setOf(429, 500, 502, 503, 504)

        fun fromEnv(): LlmProvider? {
            val key = System.getenv("LLM_API_KEY")?.trim().orEmpty()
            if (key.isBlank()) return null
            val base = System.getenv("LLM_BASE_URL")?.trim().takeUnless { it.isNullOrBlank() } ?: "https://api.openai.com/v1"
            val fast = System.getenv("LLM_MODEL_FAST")?.trim().takeUnless { it.isNullOrBlank() } ?: "gpt-4o-mini"
            val deep = System.getenv("LLM_MODEL_DEEP")?.trim().takeUnless { it.isNullOrBlank() } ?: fast
            val fallback = System.getenv("LLM_MODEL_FALLBACK")?.trim().takeUnless { it.isNullOrBlank() }
            val jsonMode = System.getenv("LLM_JSON_MODE")?.toBooleanStrictOrNull() ?: true
            val maxTokens = System.getenv("LLM_MAX_TOKENS")?.toIntOrNull()?.coerceIn(800, 8_000) ?: 3000
            return OpenAiCompatibleProvider(base, key, fast, deep, jsonMode, fallback, maxTokens)
        }
    }
}
