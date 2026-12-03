package com.aldointelligence.kontekscek.backend

import kotlinx.serialization.json.jsonObject

/**
 * Model kadang membungkus JSON dengan markdown atau menambahkan kalimat
 * sebelum/sesudah JSON. Ambil objek JSON pertama yang valid tanpa mencatat isi.
 */
internal object ProviderJson {
    fun extractObject(raw: String): String? {
        val cleaned =
            raw.trim()
                .removePrefix("```json")
                .removePrefix("```JSON")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()

        decodeObject(cleaned)?.let { return it }

        val start = cleaned.indexOf('{')
        if (start < 0) return null

        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until cleaned.length) {
            val char = cleaned[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
            } else {
                when (char) {
                    '"' -> inString = true
                    '{' -> depth += 1
                    '}' -> {
                        depth -= 1
                        if (depth == 0) {
                            val candidate = cleaned.substring(start, index + 1)
                            if (decodeObject(candidate) != null) return candidate
                        }
                    }
                }
            }
        }
        return null
    }

    private fun decodeObject(text: String): String? =
        runCatching {
            ApiJson.parseToJsonElement(text).jsonObject
            text
        }.getOrNull()
}
